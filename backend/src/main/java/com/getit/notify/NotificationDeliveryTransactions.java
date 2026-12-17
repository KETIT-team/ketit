package com.getit.notify;

import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 발송 결과를 대기줄에 적는 트랜잭션. 발송 자체는 {@link NotificationDeliveryService}가 이 밖에서
 * 한다({@code AP-NOTIFY-001}).
 *
 * <p>클래스를 나눈 이유는 {@code RefundTransactions}와 같다 — 같은 빈 안에서 자기
 * {@code @Transactional} 메서드를 부르면 프록시를 거치지 않아 경계가 사라진다.
 *
 * <p><b>내가 보낸 그 내용일 때만 적는다.</b> 보내는 동안 같은 채팅방에 새 메시지가 오면 그 줄은
 * 새 내용으로 바뀐다({@link NotificationDeliveryRepository#refresh}). 그때 줄을 지우면 새 메시지가
 * 사라지므로 그대로 두고, 다음 주기가 새 내용을 보낸다.
 */
@Service
public class NotificationDeliveryTransactions {

    private final NotificationDeliveryRepository deliveries;

    public NotificationDeliveryTransactions(NotificationDeliveryRepository deliveries) {
        this.deliveries = deliveries;
    }

    /** 다 보냈거나 보낼 수 없는 줄을 지운다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void remove(NotificationDelivery handled) {
        deliveries.findUnchangedForUpdate(handled.getId(), handled.getNextAttemptAt())
                .ifPresent(deliveries::delete);
    }

    /**
     * 실패 1회를 적는다.
     *
     * @return 실패를 적은 줄. 보내는 사이 내용이 바뀌어 적지 않았으면 비어 있다
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<NotificationDelivery> recordFailure(NotificationDelivery attempted,
            Instant nextAttemptAt, int maxAttempts, Instant now) {
        Optional<NotificationDelivery> delivery =
                deliveries.findUnchangedForUpdate(attempted.getId(), attempted.getNextAttemptAt());
        delivery.ifPresent(found -> found.failed(nextAttemptAt, maxAttempts, now));
        return delivery;
    }
}
