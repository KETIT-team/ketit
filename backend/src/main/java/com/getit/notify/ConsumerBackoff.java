package com.getit.notify;

import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * 소비자가 메시지를 처리하지 못했을 때 어떻게 큐로 돌려보낼지 정한다(설계 §6.2·§6.3).
 *
 * <p><b>두 갈래다.</b>
 * <ul>
 *   <li><b>기반 장애</b>(DB 연결 실패, 트랜잭션 시작 실패, 잠금 충돌처럼 다시 하면 될 수 있는 것):
 *       리스너 스레드에서 잠시 기다린 뒤 {@code basicNack(requeue=true)}. 쿼럼 큐에서 nack은 배달
 *       횟수({@code delivery-count})를 올리지 않으므로(RabbitMQ 4.3, quorum-queues 문서 "When is
 *       delivery count incremented?") DB가 오래 내려가 있어도 메시지가 DLQ로 넘어가지 않는다. 대기는
 *       연속 실패마다 {@code getit.notification.consumer-backoff}의 다음 값으로 늘고 마지막 값에서
 *       멈춘다 — DB가 돌아올 때까지 그 간격으로 계속 돈다.
 *   <li><b>그 밖</b>(메시지 변환 실패·코드 오류): {@code basicReject(requeue=true)}. reject는 배달
 *       횟수를 올리므로 배달 한도(3)를 넘으면 브로커가 {@code notify.dlq}로 보낸다. 독 메시지가 큐를
 *       막지 않게 하려는 것이다.
 * </ul>
 *
 * <p>리스너 스레드에서만 쓴다. 소비자 하나가 스레드 하나이고 prefetch가 1이라 잠을 자도 다른 메시지를
 * 붙잡지 않는다. 푸시는 소비자가 여럿이라 연속 횟수를 <b>스레드마다 따로</b> 센다 — 함께 세면 DB가 한 번
 * 끊길 때 소비자 다섯이 한 칸씩 올려 곧바로 가장 긴 대기로 뛰고, 하나의 성공이 나머지의 횟수를 지운다.
 */
final class ConsumerBackoff {

    private final List<Duration> steps;
    private final ThreadLocal<Integer> consecutive = ThreadLocal.withInitial(() -> 0);

    ConsumerBackoff(List<Duration> steps) {
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("consumer-backoff가 비어 있다");
        }
        this.steps = List.copyOf(steps);
    }

    /** 다시 하면 될 수 있는 기반 장애인가. 원인 사슬 전체를 본다. */
    static boolean isTransient(Throwable failure) {
        Throwable t = failure;
        for (int depth = 0; t != null && depth < 16; depth++, t = t.getCause()) {
            if (t instanceof TransientDataAccessException
                    || t instanceof DataAccessResourceFailureException
                    || t instanceof RecoverableDataAccessException
                    || t instanceof CannotCreateTransactionException
                    || t instanceof SQLTransientException
                    || t instanceof SQLRecoverableException) {
                return true;
            }
        }
        return false;
    }

    /** 처리에 성공했다. 다음 장애는 첫 대기부터 다시 센다. */
    void succeeded() {
        consecutive.remove();
    }

    /**
     * 처리 실패를 큐에 돌려준다. 기반 장애면 기다렸다가 nack, 아니면 reject한다.
     *
     * <p>로그에는 예외 종류만 남긴다. 기반 장애는 DB가 돌아올 때까지 몇 초마다 반복되므로 스택을 매번
     * 찍지 않는다.
     */
    void requeue(Channel channel, long tag, RuntimeException failure, Logger log, String queue)
            throws IOException {
        if (!isTransient(failure)) {
            consecutive.remove();
            log.error("메시지를 처리하지 못해 큐로 돌려보낸다. 배달 한도를 넘으면 DLQ로 간다. queue={}, tag={}",
                    queue, tag, failure);
            channel.basicReject(tag, true);
            return;
        }
        int failures = consecutive.get();
        Duration wait = steps.get(Math.min(failures, steps.size() - 1));
        consecutive.set(failures + 1);
        log.warn("기반 장애로 메시지를 처리하지 못했다. {}ms 뒤 배달 횟수를 올리지 않고 큐로 돌려보낸다."
                        + " queue={}, tag={}, 연속={}, cause={}",
                wait.toMillis(), queue, tag, failures + 1, describe(failure));
        pause(wait);
        channel.basicNack(tag, false, true);
    }

    private static void pause(Duration wait) {
        try {
            Thread.sleep(wait.toMillis());
        } catch (InterruptedException e) {
            // 컨테이너가 멈추는 중이다. 바로 돌려보내고 인터럽트를 되살린다.
            Thread.currentThread().interrupt();
        }
    }

    private static String describe(Throwable failure) {
        StringBuilder chain = new StringBuilder(failure.getClass().getSimpleName());
        Throwable cause = failure.getCause();
        for (int depth = 0; cause != null && cause != failure && depth < 3; depth++) {
            chain.append(" <- ").append(cause.getClass().getSimpleName());
            cause = cause.getCause();
        }
        return chain.toString();
    }
}
