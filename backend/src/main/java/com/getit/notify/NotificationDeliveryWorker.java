package com.getit.notify;

import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 발송 대기줄을 주기적으로 비운다. 정본은 {@code AP-NOTIFY-001}과 설계 §5.2다.
 *
 * <p><b>이 일꾼이 멈추면 알림이 조용히 멈춘다.</b> 오류가 나지 않고 대기줄만 쌓이므로,
 * 대기 건수가 한도를 넘으면 경고 로그를 남긴다. {@code getit.scheduling.enabled=false}로
 * 끄면 발송이 전혀 일어나지 않는다. {@code getit.notification.transport=db}일 때만 뜬다 —
 * 기본값 {@code rabbit}에서는 릴레이가 큐로 보낸다(설계 §7).
 *
 * <p>PK만 읽어 줄마다 {@link NotificationDeliveryService}에 넘긴다. 줄마다 결과를 따로
 * 커밋하므로 한 줄의 실패가 나머지를 되돌리지 않는다({@code AutoConfirmScheduler}와 같은 방식).
 *
 * <p>차례로 하나씩 보낸다. 그래서 채널 구현은 응답 대기에 상한을 둬야 한다 — 한 곳이 응답하지
 * 않으면 뒤에 선 줄이 전부 기다린다.
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true",
        matchIfMissing = true)
@ConditionalOnProperty(name = "getit.notification.transport", havingValue = "db")
public class NotificationDeliveryWorker {

    private static final Logger log = LoggerFactory.getLogger(NotificationDeliveryWorker.class);

    /** 설계 §5.2의 값이다. 나머지는 다음 주기에 처리한다. */
    private static final int BATCH = 50;

    /** 한 번에 집을 수 있는 만큼 꽉 찬 상태가 이어지면 일꾼이 밀리고 있다는 뜻이다. */
    private static final int BACKLOG_WARNING = BATCH;

    private final NotificationDeliveryRepository deliveries;
    private final NotificationDeliveryService deliveryService;

    public NotificationDeliveryWorker(NotificationDeliveryRepository deliveries,
            NotificationDeliveryService deliveryService) {
        this.deliveries = deliveries;
        this.deliveryService = deliveryService;
    }

    @Scheduled(fixedDelayString = "${getit.scheduling.notification-delivery-interval:PT5S}")
    public void deliverDue() {
        List<Long> due = deliveries.findDue(Instant.now(), BATCH);
        if (due.size() >= BACKLOG_WARNING) {
            log.warn("알림 대기줄이 한 주기 처리량을 채웠다. 발송이 밀리고 있다. batch={}", due.size());
        }
        for (Long deliveryId : due) {
            try {
                deliveryService.deliver(deliveryId);
            } catch (RuntimeException e) {
                // 한 건이 터져도 나머지를 계속한다. 다음 주기에 다시 집힌다.
                log.warn("알림 발송 처리에 실패했다. delivery={}", deliveryId, e);
            }
        }
    }
}
