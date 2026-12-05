package com.getit.notify;

import com.rabbitmq.client.Channel;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;

/**
 * 웹 푸시 큐 소비자(설계 §6.2). 한 번에 한 건을 받아(prefetch 1) 수동으로 확인한다.
 *
 * <ul>
 *   <li>보낼 수 없다(구독 없음): 지울 줄이 이미 없으므로 그대로 ACK한다.
 *   <li>발송 성공: ACK.
 *   <li>발송 중 예외: 아웃박스로 되돌린 뒤({@link DeliveryRescheduler#retryLater}) ACK. 재시도는 큐의
 *       즉시 재배달이 아니라 5분 뒤 아웃박스를 거치므로 일시 장애에 기기를 두들기지 않는다.
 *   <li>발송 밖의 실패(메시지 변환, 되돌리기 중 DB 오류): ACK하지 않고 {@code basicReject(tag, true)}.
 *       쿼럼 큐의 배달 한도(3)가 차면 브로커가 {@code notify.dlq}로 보낸다.
 * </ul>
 *
 * <p>되돌리기 실패를 삼켜 ACK하면 알림이 조용히 사라진다. 그래서 {@code retryLater}는 발송
 * {@code try} 밖에 둔다.
 *
 * <p>릴레이와 같은 조건에서만 뜨고, 키가 없어 {@link WebPushChannel}이 없는 환경에서는 뜨지 않는다.
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnProperty(name = "getit.notification.transport", havingValue = "rabbit",
        matchIfMissing = true)
@Conditional(WebPushProperties.Configured.class)
public class PushConsumer {

    private static final Logger log = LoggerFactory.getLogger(PushConsumer.class);

    private final WebPushChannel pushChannel;
    private final DeliveryRescheduler rescheduler;

    PushConsumer(WebPushChannel pushChannel, DeliveryRescheduler rescheduler) {
        this.pushChannel = pushChannel;
        this.rescheduler = rescheduler;
    }

    @RabbitListener(queues = NotificationRabbitConfig.PUSH_QUEUE, containerFactory = "notifyListenerFactory")
    void onMessage(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        try {
            NotificationMessage m = NotificationMessage.fromAmqp(message);
            if (pushChannel.canSend(m.userId())) {
                RuntimeException failure = null;
                try {
                    pushChannel.send(m.userId(), m);
                } catch (RuntimeException e) {
                    failure = e;
                    log.warn("웹 푸시 발송에 실패했다. key={}", m.deliveryKey(), e);
                }
                if (failure != null) {
                    rescheduler.retryLater(m);
                }
            }
            channel.basicAck(tag, false);
        } catch (RuntimeException e) {
            log.error("웹 푸시 메시지를 처리하지 못해 큐로 돌려보낸다. tag={}", tag, e);
            channel.basicReject(tag, true);
        }
    }
}
