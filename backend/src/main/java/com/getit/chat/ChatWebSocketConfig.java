package com.getit.chat;

import com.getit.common.security.CorsProperties;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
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
    private final TaskScheduler brokerScheduler;

    /**
     * 브로커 스케줄러는 {@code @Lazy}로 받는다. 이 설정 클래스가 그 빈을 만드는 쪽이라 바로 받으면
     * 순환 참조가 된다(Spring 문서의 하트비트 예시와 같은 모양).
     */
    ChatWebSocketConfig(ChatStompInterceptor authorization, CorsProperties cors,
            @Lazy @Qualifier("messageBrokerTaskScheduler") TaskScheduler brokerScheduler) {
        this.authorization = authorization;
        this.cors = cors;
        this.brokerScheduler = brokerScheduler;
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws-chat").setAllowedOrigins(cors.allowedOrigins().toArray(String[]::new));
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // 서버 하트비트. 없으면 서버가 CONNECTED에 0,0으로 답해 클라이언트(stompjs 기본 10초)의
        // 하트비트 제안이 꺼진다. 그러면 와이파이가 끊긴 반쯤 죽은 연결이 nginx proxy_read_timeout
        // (1시간)까지 남고, ChatRoomPresenceRegistry가 그 회원을 "방을 보고 있음"으로 둬서 채팅 푸시를
        // 보내지 않는다. 10초 주기면 30초 안에 끊긴 세션이 정리된다.
        registry.enableSimpleBroker("/sub")
                .setHeartbeatValue(new long[] {10_000, 10_000})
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
