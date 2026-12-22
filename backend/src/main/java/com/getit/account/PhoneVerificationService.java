package com.getit.account;

import com.getit.account.dto.IssueChannel;
import com.getit.account.dto.PhoneCheckResponse;
import com.getit.account.dto.PhoneVerificationRequest;
import com.getit.account.dto.PhoneVerificationResponse;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.security.CurrentUserProvider;
import com.getit.common.time.Kst;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 휴대전화 인증. 계약의 정본은 docs/api/account-api.md §3이고 규범 문장은
 * {@code ACC-PHONE-001~005}다.
 *
 * <h2>방향이 반대다</h2>
 *
 * <p>서버가 코드를 보내는 것이 아니라 <b>사용자가 대표번호로 문자를 보내고 서버가 조회한다.</b>
 * 그래서 발송이 없고, 코드 대조도 소유 증명이 아니다 — 소유는 제공자 조회가 증명한다.
 * 발급은 순수한 DB 쓰기이고, 확인은 사용자가 버튼을 누른 시점의 단발 조회다. 제출받는 코드는
 * <b>티켓의 소유 증표</b>로만 쓴다({@link #check}).
 *
 * <h2>폴링을 만들지 않는다</h2>
 *
 * <p>무료 플랜이 월 10,000 호출이라 3초 간격 폴링은 인증 한 건이 최대 100호출을 먹는다. 확인은
 * 사용자가 누를 때만 일어나고, 그마저 인증 건당 {@link #MAX_CHECKS}회로 제한한다.
 *
 * <h2>제공자 호출은 트랜잭션 밖에서 한다</h2>
 *
 * <p>읽기 타임아웃이 5초라 트랜잭션 안에서 부르면 그동안 DB 커넥션을 쥔다
 * (backend-spring-convention.md의 트랜잭션 원칙). 게다가 {@link #check}에서는 증가와 호출이 한
 * 트랜잭션에 있으면 <b>제공자가 던질 때 롤백이 {@code check_count}를 지운다</b> — HTTP 호출은
 * 실제로 나갔는데 카운터는 0이라, 망가진 제공자를 상대로 무한히 예산을 태울 수 있다. 그래서
 * 확인은 세 단계다: (a) 가드 + 증가를 커밋, (b) 트랜잭션 밖에서 조회, (c) 다시 읽어 결과를 적용.
 * 삭제한 {@code recordFailedAttempt} 네이티브 쿼리가 막던 것과 같은 위험이다.
 */
@Service
public class PhoneVerificationService {

    /** 사용자가 문자를 보낼 번호. OCTOMO 고객 전체가 공유하는 대표번호다. */
    public static final String SEND_TO = "1666-3538";

    /**
     * 본문 접두사.
     *
     * <p>대표번호를 모든 고객사가 공유하고 본문은 완전 일치로 대조되므로, 숫자만 보내면 같은
     * 시간대 다른 서비스의 코드와 겹쳐 오인증이 될 수 있다. 사용자가 손으로 입력하지 않으므로
     * (QR과 {@code sms:} URI가 채운다) 길이는 부담이 아니다.
     */
    public static final String CODE_PREFIX = "GETIT ";

    /** 인증 건당 제공자 조회 상한. 월 호출 예산을 서버가 지킨다. */
    static final int MAX_CHECKS = 10;

    private static final int CODE_LENGTH = 6;
    private static final Duration CODE_TTL = Duration.ofMinutes(5);
    private static final Duration REQUEST_WINDOW = Duration.ofMinutes(3);
    private static final int MAX_REQUESTS_PER_WINDOW = 3;

    private final PhoneVerificationRepository verificationRepository;
    private final UserRepository userRepository;
    private final CurrentUserProvider currentUserProvider;
    private final ObjectProvider<OctomoClient> octomoClient;
    private final TransactionTemplate transactionTemplate;
    private final PasswordEncoder passwordEncoder;
    private final LoginAttemptLimit loginAttempts;
    private final SecureRandom random = new SecureRandom();

    /**
     * 같은 번호의 발급을 한 줄로 세우는 잠금. 발급 상한은 "세고 나서 넣기"라 동시에 오면 모두 통과한다. 처음 보는
     * 번호는 잠글 행이 없어 DB 잠금으로는 막지 못한다. 번호를 나눠 담으므로 다른 번호끼리는 대개 기다리지 않는다.
     * 서버 메모리라 인스턴스가 하나라는 전제 위에 있다(backend/CLAUDE.md "운영 제약").
     */
    private final Lock[] issueLocks = Stream.generate(ReentrantLock::new).limit(64).toArray(Lock[]::new);

    public PhoneVerificationService(
            PhoneVerificationRepository verificationRepository,
            UserRepository userRepository,
            CurrentUserProvider currentUserProvider,
            ObjectProvider<OctomoClient> octomoClient,
            PlatformTransactionManager transactionManager,
            PasswordEncoder passwordEncoder,
            LoginAttemptLimit loginAttempts) {
        this.verificationRepository = verificationRepository;
        this.userRepository = userRepository;
        this.currentUserProvider = currentUserProvider;
        this.octomoClient = octomoClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.passwordEncoder = passwordEncoder;
        this.loginAttempts = loginAttempts;
    }

    /**
     * 발급. 같은 번호·같은 목적의 이전 미소진 건은 이 요청으로 밀려난다 — 살아 있는 건은
     * 항상 최대 1개다.
     *
     * <p><b>{@code PASSWORD_RESET}은 번호 선점 여부를 보지 않는다.</b> 여기서 409를 내면 그
     * 번호로 가입한 계정이 있는지가 드러난다. 계정 존재는 소유를 증명한 뒤에야 알려 준다.
     */
    public PhoneVerificationResponse request(PhoneVerificationRequest request, String address) {
        String confirmedHash = request.purpose() == VerificationPurpose.CHANGE
                ? requireCurrentPassword(request.currentPassword(), address)
                : null;
        PhoneVerification issued = issueInTurn(request, confirmedHash);

        // QR은 커밋 이후에 만든다 — 제공자 호출이므로 트랜잭션 안에 두지 않는다.
        String qrCode = request.channelOrDefault() == IssueChannel.PC
                ? provider().qrCodeDataUrl(issued.getCode())
                : null;
        return PhoneVerificationResponse.of(issued, SEND_TO, smsUri(issued.getCode()), qrCode);
    }

    /**
     * 번호 교체는 현재 비밀번호를 다시 받는다({@code ACC-PHONE-006}). 번호는 비밀번호를 되찾는 유일한
     * 수단이라({@code ACC-AUTH-008}) 액세스 토큰만으로 바꿀 수 있으면, 훔친 토큰(만료까지 24시간,
     * {@code ACC-AUTH-005})이 번호 교체 → 재설정으로 영구 탈취가 된다.
     *
     * <p>번호 선점(409) 검사보다 먼저 한다 — 비밀번호를 모르는 사람에게 그 번호의 가입 여부를 알려 주지
     * 않는다. 대조 전에 로그인과 같은 시도 상한을 센다({@code ACC-AUTH-009}). 안 세면 이 경로가 토큰을 쥔
     * 사람의 무제한 비밀번호 대입 창구가 된다. 틀린 값은 401이 아니라 422다 — 401은 화면이 세션 만료로
     * 읽고 로그아웃시킨다.
     *
     * @return 대조에 쓴 해시. 발급 트랜잭션이 그사이 비밀번호가 바뀌지 않았는지 다시 본다
     */
    private String requireCurrentPassword(String currentPassword, String address) {
        Long userId = currentUserProvider.requireUserId();
        if (currentPassword == null || currentPassword.isBlank()) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "currentPassword", "CURRENT_PASSWORD_REQUIRED", "현재 비밀번호를 입력해 주세요.")));
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ErrorCode.UNAUTHENTICATED));
        Instant now = Kst.now();
        loginAttempts.acquire(address, user.getEmail(), now);
        if (!passwordEncoder.matches(currentPassword, user.passwordHash())) {
            throw currentPasswordMismatch();
        }
        loginAttempts.succeeded(address, user.getEmail(), now);
        return user.passwordHash();
    }

    private static ApiException currentPasswordMismatch() {
        return ApiException.validation(List.of(new FieldErrorItem(
                "currentPassword", "CURRENT_PASSWORD_MISMATCH", "현재 비밀번호가 맞지 않습니다.")));
    }

    /** 커밋까지 잠금 안에서 끝낸다. 먼저 풀면 다음 요청이 아직 커밋되지 않은 발급을 세지 못한다. */
    private PhoneVerification issueInTurn(PhoneVerificationRequest request, String confirmedHash) {
        Lock lock = issueLocks[Math.floorMod(request.phoneNumber().hashCode(), issueLocks.length)];
        lock.lock();
        try {
            return transactionTemplate.execute(status -> issue(request, confirmedHash));
        } finally {
            lock.unlock();
        }
    }

    private PhoneVerification issue(PhoneVerificationRequest request, String confirmedHash) {
        VerificationPurpose purpose = request.purpose();
        String phoneNumber = request.phoneNumber();
        Long userId = purpose == VerificationPurpose.CHANGE
                ? currentUserProvider.requireUserId()
                : null;

        if (purpose == VerificationPurpose.SIGNUP
                && userRepository.existsByPhoneNumberAndPhoneVerifiedAtIsNotNull(phoneNumber)) {
            throw PhoneErrors.phoneNumberTaken();
        }
        if (purpose == VerificationPurpose.CHANGE) {
            // 대조한 뒤에 재설정이 끝났으면 여기서 멈춘다. 재설정은 이미 있는 교체만 버리므로, 이 발급이 그 뒤에
            // 커밋되면 옛 비밀번호로 시작한 교체가 살아남는다(로그인과 같은 이유 — ACC-AUTH-008).
            if (!userRepository.currentPasswordHash(userId).filter(confirmedHash::equals).isPresent()) {
                throw currentPasswordMismatch();
            }
            requireNotTakenByOthers(phoneNumber, userId);
        }

        Instant now = Kst.now();
        if (verificationRepository.countByPhoneNumberAndCreatedAtAfter(
                phoneNumber, now.minus(REQUEST_WINDOW)) >= MAX_REQUESTS_PER_WINDOW) {
            throw PhoneErrors.tooManyRequests(REQUEST_WINDOW);
        }

        List<PhoneVerification> previous = verificationRepository
                .findByPhoneNumberAndPurposeAndConsumedAtIsNull(phoneNumber, purpose);
        previous.forEach(verification -> verification.consume(now));

        String code = CODE_PREFIX + randomDigits();
        return verificationRepository.save(PhoneVerification.issue(
                userId, purpose, phoneNumber, code, now.plus(CODE_TTL)));
    }

    /**
     * 확인. 사용자가 문자를 보낸 뒤 버튼을 누를 때 호출되며, 그때 제공자를 한 번 조회한다.
     *
     * <p>발급 응답의 코드를 함께 제출해야 한다. {@code phoneVerificationId}는 순차 BIGINT라
     * 소유 증표가 되지 못한다 — 코드가 그 역할을 한다. 불일치는 403이고 {@code check_count}를
     * 한 칸 태운다.
     *
     * <p>이미 성립한 건에 (같은 코드로) 다시 부르면 조회 없이 {@code verified = true}를
     * 돌려준다 — 화면이 새로고침되는 경우가 있고, 그때마다 호출 예산을 쓸 이유가 없다.
     *
     * <p>{@code @Transactional}이 없는 것은 의도다 — 클래스 주석의 "제공자 호출은 트랜잭션
     * 밖에서 한다"를 보라.
     */
    public PhoneCheckResponse check(Long verificationId, String code) {
        // 제공자 빈은 카운터를 커밋하기 전에 확인한다 — 빈이 없어 503으로 끝날 요청이
        // 조회 예산을 한 칸 태우면 안 된다. 프로세스 밖으로 나가지도 않은 호출이다.
        OctomoClient provider = provider();
        PhoneVerification counted = transactionTemplate.execute(
                status -> beginCheck(verificationId, code));

        if (counted == null) {
            // 코드 불일치. 증가는 위 트랜잭션에서 이미 커밋됐다 — 트랜잭션 안에서 던지면
            // 롤백이 증가를 지워 추측 시도가 공짜가 된다. 남의 티켓을 내민 것이므로 403이다.
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
        if (counted.isVerified()) {
            return PhoneCheckResponse.of(counted);
        }
        boolean delivered = provider.messageExists(counted.getPhoneNumber(), counted.getCode());
        return transactionTemplate.execute(status -> finishCheck(verificationId, delivered));
    }

    /**
     * (a) 가드와 조회 1회 증가를 커밋한다. 이 트랜잭션이 끝난 뒤에야 제공자를 부르므로,
     * 제공자가 던져도 카운터는 남는다.
     *
     * <p>코드가 틀리면 {@code null}을 돌려준다 — 증가를 커밋해야 하므로 여기서 던질 수 없다.
     * 403은 호출자가 낸다.
     */
    private PhoneVerification beginCheck(Long verificationId, String code) {
        // 배타 잠금으로 읽는다. 평범한 조회면 동시에 들어온 시도들이 같은 check_count를 읽고 각자 +1을
        // 써서 증가가 사라진다 — 30건을 한꺼번에 보내면 30건 모두 코드가 대조됐다(상한 10, ACC-PHONE-002).
        // 잠금 구간 안에서 제공자를 부르지 않는다. 조회는 이 트랜잭션이 커밋된 뒤다.
        PhoneVerification verification = verificationRepository.findByIdForUpdate(verificationId)
                .orElseThrow(PhoneErrors::verificationNotFound);

        // 이 경로는 permitAll이다. CHANGE만 대상 회원이 정해져 있으므로 여기서 본인을 강제한다 —
        // 아니면 익명 호출자가 남의 번호 교체를 진행시키고 예산까지 태울 수 있다.
        //
        // §3의 액터는 "USER(본인)"뿐이다. 관리자가 남의 번호를 인증해 줄 수 없다.
        if (verification.getPurpose() == VerificationPurpose.CHANGE
                && !currentUserProvider.requireUserId().equals(verification.getUserId())) {
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
        // 상한을 코드 대조보다 먼저 본다. 그래야 추측이 티켓당 10회로 묶인다 —
        // 대조 뒤에 두면 상한에 걸린 티켓이 "맞았다/틀렸다"를 여전히 흘린다.
        if (verification.getCheckCount() >= MAX_CHECKS) {
            throw PhoneErrors.tooManyChecks();
        }
        // 코드 대조는 isVerified() 조기 반환보다 앞이다. 뒤에 두면 이미 성립한 티켓을
        // 두드리는 것이 공짜가 되어, 익명 호출자가 id를 훑어 익은 티켓을 골라낼 수 있다.
        if (!verification.getCode().equals(code)) {
            // check_count는 이제 두 가지를 센다 — 제공자 호출 예산과 <b>실패한 소유 증명
            // 시도</b>. 일부러 한 칸에 합쳤다. 예산을 지키는 상한이 그대로 추측 상한이 되고,
            // 세는 곳을 둘로 나누면 둘 다 우회 경로가 생긴다.
            verification.recordCheck();
            return null;
        }
        if (verification.isVerified()) {
            return verification;
        }
        if (verification.isConsumed()) {
            throw PhoneErrors.codeDiscarded();
        }
        if (verification.isExpired(Kst.now())) {
            throw PhoneErrors.codeExpired();
        }
        verification.recordCheck();
        return verification;
    }

    /**
     * (c) 조회 결과를 적용한다. 행을 다시 읽는다 — 조회하는 사이 다른 요청이 이 건을
     * 소진했을 수 있고, 그때는 소진된 건과 똑같이 굴어야 한다.
     */
    private PhoneCheckResponse finishCheck(Long verificationId, boolean delivered) {
        // 같은 이유로 잠근다. 두 확인이 함께 "도착함"을 받으면 둘 다 성립시키고 CHANGE의 번호 교체를 두 번 한다.
        PhoneVerification verification = verificationRepository.findByIdForUpdate(verificationId)
                .orElseThrow(PhoneErrors::verificationNotFound);

        if (verification.isVerified()) {
            return PhoneCheckResponse.of(verification);
        }
        if (verification.isConsumed()) {
            throw PhoneErrors.codeDiscarded();
        }
        if (!delivered) {
            return PhoneCheckResponse.of(verification);
        }
        Instant now = Kst.now();
        verification.markVerified(now);

        // CHANGE는 여기서 흐름이 끝난다. 나머지 둘은 가입·재설정 요청이 소진한다.
        if (verification.getPurpose() == VerificationPurpose.CHANGE) {
            completeChange(verification, now);
        }
        return PhoneCheckResponse.of(verification);
    }

    /**
     * 번호 교체 마무리. 소진과 회원 갱신이 한 트랜잭션 안에 있어야 한다({@code ACC-PHONE-003}).
     *
     * <p>성립 직전에 다른 계정이 같은 번호를 인증했다면 409이고 회원 정보를 쓰지 않는다.
     */
    private void completeChange(PhoneVerification verification, Instant now) {
        Long userId = verification.getUserId();
        requireNotTakenByOthers(verification.getPhoneNumber(), userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ErrorCode.UNAUTHENTICATED));
        verification.consume(now);
        user.verifyPhone(verification.getPhoneNumber(), now);
        try {
            // 위 검사와 이 쓰기 사이에 다른 계정이 같은 번호를 인증할 수 있다. 유니크 인덱스
            // (ux_user_phone_verified)가 최종 판정자이고, 여기서 바뀌는 유니크 값은 번호뿐이다.
            userRepository.flush();
        } catch (DataIntegrityViolationException e) {
            throw PhoneErrors.phoneNumberTaken();
        }
    }

    /**
     * 게이트웨이. 키가 없는 환경에서는 빈이 없고 503이다 — 조용히 통과시키는 대체 구현을
     * 두지 않는다({@link OctomoConfig}).
     */
    private OctomoClient provider() {
        return Optional.ofNullable(octomoClient.getIfAvailable())
                .orElseThrow(PhoneErrors::providerUnavailable);
    }

    private void requireNotTakenByOthers(String phoneNumber, Long userId) {
        if (userRepository.existsByPhoneNumberAndPhoneVerifiedAtIsNotNullAndIdNot(
                phoneNumber, userId)) {
            throw PhoneErrors.phoneNumberTaken();
        }
    }

    /** 6자리 숫자. 앞자리 0도 나온다 — 문자열이므로 잃지 않는다. */
    private String randomDigits() {
        StringBuilder digits = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            digits.append(random.nextInt(10));
        }
        return digits.toString();
    }

    /**
     * 모바일에서 누르면 본문이 채워진 문자 앱이 열린다. 제공자 호출이 필요 없다.
     *
     * <p><b>공백은 {@code +}가 아니라 {@code %20}이다.</b> {@link URLEncoder}는 폼 인코딩이라
     * 공백을 {@code +}로 바꾸는데, {@code sms:} URI의 body는 폼이 아니라 그대로 문자 본문이
     * 된다. 그러면 사용자가 {@code "GETIT+482913"}을 보내고 OCTOMO는 본문을 완전 일치로
     * 대조하므로 기본 경로(모바일)가 영원히 성립하지 않는다(설계 §2.2·§5.1).
     */
    private static String smsUri(String code) {
        return "sms:" + SEND_TO + "?body="
                + URLEncoder.encode(code, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
