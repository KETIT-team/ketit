package com.getit.notify;

import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.amqp.autoconfigure.RabbitTemplateCustomizer;
import org.springframework.boot.actuate.endpoint.SecurityContext;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.actuate.endpoint.AdditionalHealthEndpointPath;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroup;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroupsPostProcessor;
import org.springframework.boot.health.actuate.endpoint.HttpCodeStatusMapper;
import org.springframework.boot.health.actuate.endpoint.StatusAggregator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 알림 큐 토폴로지. 정본은 설계 §7이다.
 *
 * <p>푸시·SMS 큐는 quorum이다. {@code x-overflow=reject-publish}는 길이 상한을 걸려고 둔 것이 아니라
 * ({@code x-max-length}가 없다) {@code at-least-once} 데드레터의 전제 조건이라 둔다 — 쿼럼 큐는 이 둘이
 * 함께일 때만 DLQ 이동을 확인한 뒤 원본을 지운다(설계 §7). 배달 횟수가 한도(3)를 넘으면
 * {@code notify.dlq}에 쌓인다. reject만 횟수를 올리고 nack은 올리지 않는다({@link ConsumerBackoff}).
 *
 * <p>{@link RabbitTemplate}은 발행에 별도 연결을 쓴다({@code usePublisherConnection}). 메모리·디스크
 * 경보로 브로커가 발행 연결을 막아도 소비자 연결의 ACK는 계속 흐르게 하려는 것이다(Spring AMQP
 * 문서 "Using a Separate Connection").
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

    /** Boot RabbitMQ 지표의 이름. {@code rabbitHealthIndicator}/{@code rabbitHealthContributor} 빈에서 온다. */
    static final String BROKER_HEALTH = "rabbit";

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

    /**
     * RabbitMQ 지표({@code rabbit})를 루트 {@code /actuator/health}의 집계에서 뺀다. 브로커 상태는
     * {@code notify} 그룹(application.yml)에서만 본다.
     *
     * <p>브로커가 죽어도 거래는 아웃박스에만 쓰므로 멈추지 않는다(설계 §7). 루트에 넣으면 그 동안 앱이
     * 503 DOWN으로 보이고, 루트가 UP인지 보는 배포 게이트(Jenkinsfile)도 막힌다. Boot 4.1에는 루트에서
     * 지표를 빼는 프로퍼티가 없어(그룹의 include·exclude만 있다) 루트 그룹의 소속 판정만 감싼다.
     */
    @Bean
    HealthEndpointGroupsPostProcessor notifyBrokerOutOfRootHealth() {
        return groups -> {
            Map<String, HealthEndpointGroup> additional = new LinkedHashMap<>();
            for (String name : groups.getNames()) {
                additional.put(name, groups.get(name));
            }
            return HealthEndpointGroups.of(new WithoutMember(groups.getPrimary(), BROKER_HEALTH), additional);
        };
    }

    /** 한 지표만 빼고 나머지는 원래 그룹에 맡긴다. */
    private record WithoutMember(HealthEndpointGroup delegate, String excluded) implements HealthEndpointGroup {

        @Override
        public boolean isMember(String name) {
            return !excluded.equals(name) && delegate.isMember(name);
        }

        @Override
        public boolean showComponents(SecurityContext securityContext) {
            return delegate.showComponents(securityContext);
        }

        @Override
        public boolean showDetails(SecurityContext securityContext) {
            return delegate.showDetails(securityContext);
        }

        @Override
        public StatusAggregator getStatusAggregator() {
            return delegate.getStatusAggregator();
        }

        @Override
        public HttpCodeStatusMapper getHttpCodeStatusMapper() {
            return delegate.getHttpCodeStatusMapper();
        }

        @Override
        public @Nullable AdditionalHealthEndpointPath getAdditionalPath() {
            return delegate.getAdditionalPath();
        }
    }

    /** 발행은 소비자와 다른 연결로 한다. Boot에는 이 설정의 프로퍼티가 없어 커스터마이저로 건다. */
    @Bean
    RabbitTemplateCustomizer notifyPublisherConnection() {
        return template -> template.setUsePublisherConnection(true);
    }

    /**
     * 웹 푸시: 소비자 {@code push-concurrency}개. 한 건의 시간이 거의 푸시 서비스 응답 대기라 여럿이 나눠
     * 기다린다. prefetch는 1로 둔다 — 소비자가 미리 쥔 메시지에는 우선순위가 듣지 않는다.
     */
    @Bean
    SimpleRabbitListenerContainerFactory notifyPushListenerFactory(ConnectionFactory connectionFactory,
            NotificationTransportProperties properties,
            @Value("${getit.scheduling.enabled:true}") boolean schedulingEnabled) {
        return listenerFactory(connectionFactory, properties.pushConcurrency(), schedulingEnabled);
    }

    /**
     * 문자: 소비자 1개. 솔라피에 멱등키가 없어 같은 {@code delivery_key}를 둘이 동시에 처리하면 이중 과금이
     * 된다(설계 §6.3). 설정으로 열어 두지 않는다.
     */
    @Bean
    SimpleRabbitListenerContainerFactory notifySmsListenerFactory(ConnectionFactory connectionFactory,
            @Value("${getit.scheduling.enabled:true}") boolean schedulingEnabled) {
        return listenerFactory(connectionFactory, 1, schedulingEnabled);
    }

    /** 수동 ACK, prefetch 1, 고정 소비자 수. */
    private static SimpleRabbitListenerContainerFactory listenerFactory(ConnectionFactory connectionFactory,
            int consumers, boolean schedulingEnabled) {
        SimpleRabbitListenerContainerFactory factory = new SimpleRabbitListenerContainerFactory();
        factory.setConnectionFactory(connectionFactory);
        factory.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        factory.setPrefetchCount(1);
        factory.setConcurrentConsumers(consumers);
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
