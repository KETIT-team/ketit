package com.getit.chat;

import com.getit.common.security.CorsProperties;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.simp.config.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.config.annotation.*;

@Configuration
@EnableWebSocketMessageBroker
class ChatWebSocketConfig implements WebSocketMessageBrokerConfigurer {
    private final ChatStompInterceptor authorization;
    private final CorsProperties cors;
    private final Duration heartbeat;

    ChatWebSocketConfig(ChatStompInterceptor authorization, CorsProperties cors,
            @Value("${app.chat.heartbeat}") Duration heartbeat) {
        this.authorization = authorization;
        this.cors = cors;
        this.heartbeat = heartbeat;
    }

    /**
     * 확인 신호만 보내는 스레드. 정산·결제 대사 같은 예약 작업과 나눠 쓰면, 그쪽이 은행 응답을 기다리는 동안
     * 신호가 밀려 멀쩡한 채팅 연결이 끊긴다. {@code autowireCandidate = false}는 {@code @Scheduled}가 이 한 개짜리
     * 스레드를 자기 것으로 고르지 않게 한다.
     */
    @Bean(autowireCandidate = false)
    ThreadPoolTaskScheduler chatHeartbeatScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("chat-heartbeat-");
        return scheduler;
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
        registry.enableSimpleBroker("/sub")
                .setTaskScheduler(chatHeartbeatScheduler())
                .setHeartbeatValue(new long[] {heartbeat.toMillis(), heartbeat.toMillis()});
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
