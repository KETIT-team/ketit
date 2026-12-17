package com.getit.billing;

import com.getit.contract.CardPaymentGateway;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 카드 승인·확정·취소·조회 게이트웨이 배선.
 *
 * <p>{@link BillingGatewayConfig}와 같은 패턴이다 — 시크릿키가 있으면 진짜 클라이언트를
 * {@code @Primary}로 올리고, 없으면 {@code com.getit.contract.stub}의 스텁이 남는다.
 * {@code @Primary}를 쓰는 이유는 {@code @ConditionalOnMissingBean}이 일반
 * {@code @Configuration} 사이에서는 등록 순서에 좌우되기 때문이다.
 *
 * <p><b>{@code getit.toss.secret-key}에 기본값을 두지 않는다.</b> 빈 문자열이라도 값이 있으면
 * {@code @ConditionalOnProperty}가 "설정됨"으로 보고 인증이 깨진 클라이언트를 올린다 —
 * 그러면 모든 결제가 401을 받고, §4.3 분류상 그건 {@code UNKNOWN}이라 결제마다 관리자 확인
 * 대기열에 쌓인다. 키가 없으면 스텁이 남아 시끄럽게 실패하는 편이 훨씬 낫다.
 */
@Configuration
public class CardGatewayConfig {

    private static final Logger log = LoggerFactory.getLogger(CardGatewayConfig.class);

    /** 승인은 사용자가 기다리는 호출이라 빌링키 발급보다 짧게 잡는다. */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    @Bean
    @Primary
    @ConditionalOnProperty(prefix = "getit.toss", name = "secret-key")
    public CardPaymentGateway tossCardPaymentGateway(TossPaymentsProperties properties) {
        log.info("토스페이먼츠 카드 게이트웨이를 사용한다. baseUrl={}", properties.baseUrl());
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT);
        factory.setReadTimeout(READ_TIMEOUT);
        return new TossCardPaymentGateway(properties, RestClient.builder().requestFactory(factory));
    }
}
