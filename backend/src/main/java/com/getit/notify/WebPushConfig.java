package com.getit.notify;

import java.net.http.HttpClient;
import java.security.GeneralSecurityException;
import java.security.Security;
import java.time.Duration;
import nl.martijndwars.webpush.PushService;
import nl.martijndwars.webpush.jwt.nimbus.NimbusJwtFactory;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * 웹 푸시 발송기 빈. 공개키·개인키·subject 셋 다 설정된 환경에서만 만들어진다 —
 * 빈 조건이 바로 {@link WebPushProperties#isConfigured()}다({@link WebPushProperties.Configured}가
 * 그 메서드를 그대로 호출한다). 판정을 두 곳에 따로 적지 않으므로 갈라질 수 없다.
 *
 * <p>{@code subject}까지 조건에 넣는 이유: VAPID는 서명하는 JWT에 {@code sub} 클레임이 필수이고,
 * Apple의 푸시 서비스는 그게 없는 요청을 거부한다. 키만 있고 subject가 없는 환경은 발송이 항상
 * 실패하므로, 빈을 만들어 놓고 보내는 시점에 매번 실패하게 두느니 시작 시점에 아예 빈을 만들지
 * 않는 편이 낫다.
 *
 * <p>{@link WebPushProperties}는 조건 없이 여기서 등록한다 — Task 9의 공개키 조회 API가 키가
 * 없는 환경에서도 그 빈을 주입받아야 하기 때문이다. 조건은 {@code PushService} 빈 메서드에만 건다.
 *
 * <p>{@code PushService}는 요청마다 VAPID JWT를 서명하고 본문을 aes128gcm으로 암호화한다.
 * 암호 구현을 직접 쓰지 않는 이유가 그것이다.
 */
@Configuration
@EnableConfigurationProperties(WebPushProperties.class)
class WebPushConfig {

    private static final Logger log = LoggerFactory.getLogger(WebPushConfig.class);

    /** 연결 상한. 문자 발송과 같은 값이다. 응답까지의 상한은 {@link WebPushSender}가 갖는다. */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);

    /**
     * 키 없는 환경에서 기동은 계속하되, 기본 알림 채널이 꺼진 채로 뜬다는 사실을 시작 시점에
     * 한 번 알린다({@code .env.example}이 경고하는 그 실패 모드). {@link WebPushProperties}는
     * 조건 없이 항상 등록되므로 이 러너도 키가 없는 환경에서 안전하게 동작한다.
     */
    @Bean
    ApplicationRunner webPushConfigurationSignal(WebPushProperties properties) {
        return args -> {
            if (!properties.isConfigured()) {
                log.warn("웹 푸시 VAPID 키가 설정되지 않았다 — 기본 알림 채널(WEB_PUSH)이 꺼진 채로 "
                        + "기동한다. GETIT_PUSH_VAPID_PUBLIC_KEY/PRIVATE_KEY/SUBJECT를 채워야 한다");
            }
        };
    }

    /**
     * 키 파싱이 secp256r1 곡선을 "BC" 제공자 이름으로 찾는다. 등록되지 않으면
     * {@code NoSuchProviderException}이 난다. 이미 등록돼 있으면 이 호출은 아무 일도 하지 않는다.
     *
     * <p>다른 주소로 넘기는 응답을 따라가지 않는다. 따라가면 {@link PushEndpoints}가 확인한 주소가
     * 아닌 곳으로 요청이 나간다.
     */
    @Bean(destroyMethod = "close")
    @Conditional(WebPushProperties.Configured.class)
    PushService pushService(WebPushProperties properties) throws GeneralSecurityException {
        Security.addProvider(new BouncyCastleProvider());
        // 라이브러리 기본값은 HttpClient.newHttpClient()라 연결 타임아웃이 없다. 엔드포인트는
        // 브라우저(=회원)가 정하므로, 응답하지 않는 호스트 하나가 발송 워커 전체를 멈출 수 있다.
        // 요청 전체 상한은 WebPushSender가 건다.
        return PushService.builder()
                .withVapidPublicKey(properties.publicKey())
                .withVapidPrivateKey(properties.privateKey())
                .withVapidSubject(properties.subject())
                .withJwtFactory(new NimbusJwtFactory())
                .withHttpClient(HttpClient.newBuilder()
                        .connectTimeout(CONNECT_TIMEOUT)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build())
                .build();
    }
}
