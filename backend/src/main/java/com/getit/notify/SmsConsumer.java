package com.getit.notify;

import com.getit.account.SmsSendResult;
import com.getit.account.SmsSender;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientResponseException;

/**
 * 문자 큐 소비자(설계 §6.3). 한 번에 한 건을 받아(prefetch 1) 수동으로 확인한다.
 *
 * <p>솔라피에는 멱등키가 없으므로 <b>시작 기록 + 조회 복구</b>로 중복 과금을 좁힌다.
 * <ol>
 *   <li>{@code sms_send_attempt}를 읽는다. 완료 기록이 있으면 ACK만 한다.
 *   <li>없으면 {@code started_at}을 자기 트랜잭션으로 커밋한 뒤 보낸다. 시작만 있으면 솔라피를
 *       {@code started_at - 1분}부터 조회해 접수된 건이 있으면 완료로 기록한다. 못 찾거나 조회가
 *       실패하면 <b>다시 보낸다</b> — 누락보다 중복을 택한다(2026-12-05 사용자 결정).
 *   <li>발송 결과: 접수는 완료 기록, 1069는 1분 뒤로 미룸(첫 시도로부터 60분이 지나면 포기),
 *       확정 거절은 포기, 응답 없는 실패는 5분 뒤 재시도.
 * </ol>
 *
 * <p>ACK하지 않는 경우는 하나다. 메시지 변환·DB 오류·되돌리기 실패처럼 이 처리 자체가 실패한 때는
 * {@link ConsumerBackoff}가 큐로 돌려보낸다. DB 연결 실패 같은 기반 장애는 잠시 기다린 뒤 배달 횟수를
 * 올리지 않는 nack으로(DB가 돌아올 때까지 DLQ로 가지 않는다), 메시지 변환 실패 같은 독 메시지는
 * reject로 돌려보내 배달 한도(3)가 차면 DLQ로 간다. 되돌리기 실패를 삼켜 ACK하면 알림이 조용히
 * 사라지므로, 되돌리기는 발송 {@code try} 밖에서 한다.
 *
 * <p>번호·본문은 로그에 남기지 않는다.
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(name = "getit.notification.transport", havingValue = "rabbit",
        matchIfMissing = true)
public class SmsConsumer {

    private static final Logger log = LoggerFactory.getLogger(SmsConsumer.class);

    /** 1069가 이 시간 넘게 이어지면 같은 문자의 재발송이 계속 막히는 것으로 보고 포기한다. */
    static final Duration RATE_LIMIT_GIVE_UP = Duration.ofMinutes(60);

    /** 조회 시작 시각의 여유. 시계 차이와 접수 직전 기록을 놓치지 않게 한다. */
    private static final Duration LOOKUP_MARGIN = Duration.ofMinutes(1);

    private final SmsChannel smsChannel;
    private final SmsSender smsSender;
    private final SmsSendAttemptRepository attempts;
    private final DeliveryRescheduler rescheduler;
    private final TransactionTemplate inNewTransaction;
    private final ConsumerBackoff backoff;

    SmsConsumer(SmsChannel smsChannel, SmsSender smsSender, SmsSendAttemptRepository attempts,
            DeliveryRescheduler rescheduler, PlatformTransactionManager transactionManager,
            NotificationTransportProperties properties) {
        this.smsChannel = smsChannel;
        this.smsSender = smsSender;
        this.attempts = attempts;
        this.rescheduler = rescheduler;
        this.inNewTransaction = new TransactionTemplate(transactionManager);
        this.inNewTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.backoff = new ConsumerBackoff(properties.consumerBackoff());
    }

    @RabbitListener(queues = NotificationRabbitConfig.SMS_QUEUE, containerFactory = "notifySmsListenerFactory")
    void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        try {
            handle(NotificationMessage.fromAmqp(message));
            channel.basicAck(tag, false);
            backoff.succeeded();
        } catch (RuntimeException e) {
            backoff.requeue(channel, tag, e, log, NotificationRabbitConfig.SMS_QUEUE);
        }
    }

    private void handle(NotificationMessage m) {
        // 설정을 끄거나 번호 인증이 풀렸으면 보내지 않는다. 기록도 남기지 않는다.
        if (!smsChannel.canSend(m.userId())) {
            return;
        }
        Optional<String> phone = smsChannel.verifiedPhoneNumber(m.userId());
        if (phone.isEmpty()) {
            return;
        }
        SmsSendAttempt attempt = attempts.findById(m.deliveryKey()).orElse(null);
        if (attempt != null && attempt.getCompletedAt() != null) {
            return;
        }
        Instant startedAt;
        if (attempt == null) {
            startedAt = recordStart(m);
        } else {
            startedAt = attempt.getStartedAt();
            Optional<String> found = lookup(phone.get(), startedAt, m.deliveryKey());
            if (found.isPresent()) {
                recordCompletion(m.deliveryKey(), found.get());
                return;
            }
        }
        send(m, phone.get(), startedAt);
    }

    private void send(NotificationMessage m, String phone, Instant startedAt) {
        SmsSendResult result = null;
        RuntimeException failure = null;
        try {
            result = smsSender.send(phone, smsChannel.text(m.title(), m.body(), m.path()), m.deliveryKey());
        } catch (RuntimeException e) {
            failure = e;
            // 접수됐는지 모른다. 시작 기록이 남아 있으니 다음 배달이 조회로 확인한다.
            log.warn("문자 발송 응답을 받지 못했다. key={}, cause={}", m.deliveryKey(), describe(e));
        }
        if (failure != null) {
            rescheduler.retryLater(m);
        } else if (result instanceof SmsSendResult.Accepted accepted) {
            recordCompletion(m.deliveryKey(), accepted.messageId());
        } else if (result instanceof SmsSendResult.RateLimited) {
            if (Duration.between(startedAt, Instant.now()).compareTo(RATE_LIMIT_GIVE_UP) > 0) {
                rescheduler.abandon(m, "1069 시간 상한(60분)");
            } else {
                rescheduler.rateLimited(m);
            }
        } else if (result instanceof SmsSendResult.Rejected rejected) {
            // 미등록 발신번호·잔액 부족·수신 거부는 다시 보내도 같은 결과다.
            log.warn("문자가 확정 거절됐다. key={}, statusCode={}", m.deliveryKey(), rejected.statusCode());
            rescheduler.abandon(m);
        } else {
            throw new IllegalStateException("알 수 없는 문자 발송 결과: " + result);
        }
    }

    /**
     * 로그용 원인 요약. 예외 메시지는 쓰지 않는다 — 요청 URI가 들어 있고 목록 조회 URI에 수신 번호가
     * 실리기 때문이다.
     */
    private static String describe(RuntimeException e) {
        if (e instanceof RestClientResponseException http) {
            return e.getClass().getSimpleName() + " status=" + http.getStatusCode().value();
        }
        return e.getClass().getSimpleName();
    }

    private Optional<String> lookup(String phone, Instant startedAt, String deliveryKey) {
        try {
            return smsSender.findAccepted(phone, startedAt.minus(LOOKUP_MARGIN), deliveryKey);
        } catch (RuntimeException e) {
            log.warn("문자 접수 조회에 실패해 다시 보낸다. key={}, cause={}", deliveryKey, describe(e));
            return Optional.empty();
        }
    }

    /** 솔라피를 부르기 전에 시작 시각을 커밋한다. 이미 있으면 덮어쓰지 않는다. */
    private Instant recordStart(NotificationMessage m) {
        return inNewTransaction.execute(status -> attempts.findById(m.deliveryKey())
                .orElseGet(() -> attempts.save(
                        SmsSendAttempt.started(m.deliveryKey(), m.userId(), Instant.now())))
                .getStartedAt());
    }

    private void recordCompletion(String deliveryKey, String messageId) {
        inNewTransaction.executeWithoutResult(status -> {
            SmsSendAttempt attempt = attempts.findById(deliveryKey).orElseThrow();
            attempt.completed(messageId, Instant.now());
            attempts.save(attempt);
        });
    }
}
