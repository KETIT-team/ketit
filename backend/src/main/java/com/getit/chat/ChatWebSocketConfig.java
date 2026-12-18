package com.getit.chat;

import com.getit.common.security.CorsProperties;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.simp.config.*;
import org.springframework.web.socket.config.annotation.*;

@Configuration
@EnableWebSocketMessageBroker
class ChatWebSocketConfig implements WebSocketMessageBrokerConfigurer {
    private final ChatStompInterceptor authorization;
    private final CorsProperties cors;
    private final Duration heartbeat;
    private final TaskScheduler brokerScheduler;

    /**
     * 브로커 스케줄러는 {@code @Lazy}로 받는다. 이 설정 클래스가 그 빈을 만드는 쪽이라 바로 받으면
     * 순환 참조가 된다(Spring 문서의 하트비트 예시와 같은 모양). {@code @Scheduled} 작업은 전용
     * {@code taskScheduler}(SchedulingConfig)를 쓰므로 대사가 은행 응답을 기다려도 확인 신호가 밀리지 않는다.
     *
     * @param heartbeat 확인 신호 간격({@code app.chat.heartbeat}, 기본 10초). 테스트는 줄여서 끊김을 빨리 본다
     */
    ChatWebSocketConfig(ChatStompInterceptor authorization, CorsProperties cors,
            @Value("${app.chat.heartbeat}") Duration heartbeat,
            @Lazy @Qualifier("messageBrokerTaskScheduler") TaskScheduler brokerScheduler) {
        this.authorization = authorization;
        this.cors = cors;
        this.heartbeat = heartbeat;
        this.brokerScheduler = brokerScheduler;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws-chat").setAllowedOrigins(cors.allowedOrigins().toArray(String[]::new));
    }

    /**
     * 서로 확인 신호를 주고받는다. 휴대폰 네트워크는 말없이 끊기는 일이 많은데, 신호가 없으면 서버는 그 사람이
     * 방을 계속 보고 있다고 여겨 새 메시지 푸시를 건너뛴다({@code OFFER-CHAT-012}). 간격의 세 배 동안 아무것도
     * 오지 않으면 브로커가 세션을 닫고, 그 이벤트로 {@link ChatRoomPresenceRegistry}에서도 빠진다.
     */
    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // 서버 하트비트. 없으면 서버가 CONNECTED에 0,0으로 답해 클라이언트(stompjs 기본 10초)의
        // 하트비트 제안이 꺼진다. 그러면 와이파이가 끊긴 반쯤 죽은 연결이 nginx proxy_read_timeout
        // (1시간)까지 남고, ChatRoomPresenceRegistry가 그 회원을 "방을 보고 있음"으로 둬서 채팅 푸시를
        // 보내지 않는다. 10초 주기면 30초 안에 끊긴 세션이 정리된다.
        registry.enableSimpleBroker("/sub")
                .setHeartbeatValue(new long[] {heartbeat.toMillis(), heartbeat.toMillis()})
                .setTaskScheduler(brokerScheduler);
        registry.setApplicationDestinationPrefixes("/app");
        registry.setPreservePublishOrder(true);
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(authorization);
    }

    @Override
    public boolean configureMessageConverters(List<MessageConverter> converters) {
        converters.add(new JacksonJsonMessageConverter());
        return false;
    }
}
