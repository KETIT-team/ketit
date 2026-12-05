package com.getit.notify;

import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 알림 큐 토폴로지. 정본은 설계 §4.2다.
 *
 * <p>푸시·SMS 큐는 quorum이고 {@code reject-publish}로 가득 차면 발행을 거절한다(릴레이가 컨펌 실패로
 * 읽고 행을 대기로 되돌린다). 전달 시도가 3번 넘으면 {@code at-least-once} 데드레터로 {@code notify.dlq}에 쌓인다.
 *
 * <p>리스너 팩토리의 {@code autoStartup}은 {@code getit.scheduling.enabled}를 따른다. 스케줄링을 끈
 * 테스트가 큐를 소비하지 않게 하려는 것이다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationTransportProperties.class)
public class NotificationRabbitConfig {

    public static final String PUSH_QUEUE = "notify.push";
    public static final String SMS_QUEUE = "notify.sms";
    public static final String DLX = "notify.dlx";
    public static final String DLQ = "notify.dlq";

    private static final int DELIVERY_LIMIT = 3;

    @Bean
    DirectExchange notifyDeadLetterExchange() {
        return new DirectExchange(DLX, true, false);
    }

    @Bean
    Queue notifyPushQueue() {
        return workQueue(PUSH_QUEUE);
    }

    @Bean
    Queue notifySmsQueue() {
        return workQueue(SMS_QUEUE);
    }

    @Bean
    Queue notifyDeadLetterQueue() {
        return QueueBuilder.durable(DLQ).quorum().build();
    }

    @Bean
    Binding notifyDlqPushBinding(Queue notifyDeadLetterQueue, DirectExchange notifyDeadLetterExchange) {
        return BindingBuilder.bind(notifyDeadLetterQueue).to(notifyDeadLetterExchange).with(PUSH_QUEUE);
    }

    @Bean
    Binding notifyDlqSmsBinding(Queue notifyDeadLetterQueue, DirectExchange notifyDeadLetterExchange) {
        return BindingBuilder.bind(notifyDeadLetterQueue).to(notifyDeadLetterExchange).with(SMS_QUEUE);
    }

    /** 수동 ACK, prefetch 1, 동시성 1. 같은 큐의 메시지를 한 번에 하나씩 처리한다. */
    @Bean
    SimpleRabbitListenerContainerFactory notifyListenerFactory(ConnectionFactory connectionFactory,
            @Value("${getit.scheduling.enabled:true}") boolean schedulingEnabled) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        factory.setPrefetchCount(1);
        factory.setConcurrentConsumers(1);
        factory.setMaxConcurrentConsumers(1);
        factory.setAutoStartup(schedulingEnabled);
        return factory;
    }

    private static Queue workQueue(String name) {
        return QueueBuilder.durable(name).quorum()
                .overflow(QueueBuilder.Overflow.rejectPublish)
                .deliveryLimit(DELIVERY_LIMIT)
                .deadLetterExchange(DLX)
                .deadLetterRoutingKey(name)
                .withArgument("x-dead-letter-strategy", "at-least-once")
                .build();
    }
}
