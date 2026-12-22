package com.getit.account;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 비밀번호를 무한정 맞혀 보지 못하게 하는 로그인 시도 제한({@code ACC-AUTH-009}).
 *
 * <p>두 가지로 센다. 한 주소에서 한 계정을 여러 번 틀리는 것과, 한 주소에서 계정을 바꿔 가며 같은 비밀번호를
 * 넣어 보는 것이다. <b>계정만으로 세지 않는다</b> — 남의 이메일로 일부러 틀려서 주인의 로그인을 막을 수 있다.
 *
 * <p>비밀번호를 대조하기 <b>전에</b> 센다. 틀린 뒤에 세면 한꺼번에 보낸 요청이 전부 상한 아래로 보고 통과한다.
 *
 * <p>단일 앱 인스턴스의 메모리 창이다({@code SearchChatRateLimit}과 같은 전제). 서버를 다시 켜면 지워진다.
 */
@Component
class LoginAttemptLimit {

    static final int PER_ACCOUNT = 10;
    /** 학교·회사처럼 여러 사람이 한 주소를 쓰는 곳이 막히지 않도록 넉넉히 둔다. 성공한 로그인은 세지 않는다. */
    static final int PER_ADDRESS = 100;
    static final Duration WINDOW = Duration.ofMinutes(10);

    /** 가입할 수 있는 가장 긴 이메일({@code SignupRequest}). 더 긴 값은 계정일 수 없으므로 앞부분만 기억한다. */
    private static final int MAX_EMAIL = 120;

    private record Target(String address, String account) {

        static Target of(String address, String email) {
            return new Target(address, account(email));
        }

        static String account(String email) {
            return email.substring(0, Math.min(email.length(), MAX_EMAIL)).toLowerCase(Locale.ROOT);
        }
    }

    private final Map<Target, ArrayDeque<Instant>> byAccount = new HashMap<>();
    private final Map<String, ArrayDeque<Instant>> byAddress = new HashMap<>();
    private Instant nextSweep = Instant.MIN;

    /** 시도 하나를 센다. 상한을 넘었으면 세지 않고 429를 던진다. */
    synchronized void acquire(String address, String email, Instant now) {
        sweep(now);
        Target target = Target.of(address, email);
        if (countOf(byAddress.get(address), now) >= PER_ADDRESS || countOf(byAccount.get(target), now) >= PER_ACCOUNT) {
            throw ApiException.of(ErrorCode.RATE_LIMITED);
        }
        byAddress.computeIfAbsent(address, ignored -> new ArrayDeque<>()).addLast(now);
        byAccount.computeIfAbsent(target, ignored -> new ArrayDeque<>()).addLast(now);
    }

    /**
     * 로그인 성공. 이 계정의 기록은 지우지만 주소의 기록은 이번 것만 뺀다 — 전부 지우면 자기 계정으로 한 번씩
     * 로그인해 가며 남의 계정을 계속 시도할 수 있다.
     */
    synchronized void succeeded(String address, String email, Instant at) {
        byAccount.remove(Target.of(address, email));
        ArrayDeque<Instant> ofAddress = byAddress.get(address);
        if (ofAddress != null) {
            ofAddress.removeLastOccurrence(at);
        }
    }

    /** 비밀번호를 재설정한 회원은 어느 주소에서든 새 비밀번호로 바로 로그인할 수 있어야 한다. */
    synchronized void forget(String email) {
        String account = Target.account(email);
        byAccount.keySet().removeIf(target -> target.account().equals(account));
    }

    /** 다시 오지 않는 주소의 기록이 쌓이지 않게 1분에 한 번 비운다. */
    private void sweep(Instant now) {
        if (now.isBefore(nextSweep)) {
            return;
        }
        nextSweep = now.plus(Duration.ofMinutes(1));
        for (var attempts : List.of(byAccount.values(), byAddress.values())) {
            attempts.forEach(queue -> dropExpired(queue, now));
            attempts.removeIf(ArrayDeque::isEmpty);
        }
    }

    private static int countOf(ArrayDeque<Instant> queue, Instant now) {
        if (queue == null) {
            return 0;
        }
        dropExpired(queue, now);
        return queue.size();
    }

    private static void dropExpired(ArrayDeque<Instant> queue, Instant now) {
        Instant boundary = now.minus(WINDOW);
        while (!queue.isEmpty() && !queue.peekFirst().isAfter(boundary)) {
            queue.removeFirst();
        }
    }
}
