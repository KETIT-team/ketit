package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import java.util.List;
import nl.martijndwars.webpush.PushService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

/**
 * VAPID 키가 갖춰진 환경에서 <b>웹 푸시 채널이 실제로 등록되는지</b> 확인한다.
 *
 * <p><b>이 테스트가 없어서 웹 푸시가 통째로 죽어 있었다.</b> 예전 조건은
 * {@code @ConditionalOnBean(PushService.class)}였는데, 그 조건은 자동설정 클래스에서만 평가
 * 순서가 보장된다. 컴포넌트 스캔으로 등록되는 평범한 {@code @Component}에서는
 * {@code @Configuration}의 {@code @Bean} 메서드보다 먼저 평가돼서, 아직 등록되지 않은
 * {@code PushService}를 못 보고 {@link WebPushChannel}을 건너뛰었다. 키를 제대로 채운 환경에서도
 * 웹 푸시가 한 건도 나가지 않고, {@code notification_delivery}의 {@code WEB_PUSH} 줄은
 * "채널 빈이 없다"며 지워졌다 — 아웃박스가 없애려던 조용한 유실 그대로다.
 *
 * <p>기존 테스트가 이것을 놓친 이유는 셋이다. {@code WebPushChannelTest}는 채널을 {@code new}로
 * 직접 만들어 스프링을 거치지 않고, {@code WebPushConfigConditionTest}는 키가 <b>없을</b> 때
 * 빈이 없음만 확인하며, {@code PushSubscriptionApiTest}는 키를 설정하지만 API만 호출한다.
 * "제대로 설정하면 채널이 등록된다"를 단정하는 자리가 어디에도 없었다.
 *
 * <p>키는 폐기된 검증용 쌍이며 실제 구독을 만들 수 없다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "getit.scheduling.enabled=false",
        "getit.push.vapid.public-key=BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo",
        "getit.push.vapid.private-key=0_VWi7SefKJPtV9Vl5FzQCGgKL9Gx9u0QBl1F5GUES4",
        "getit.push.vapid.subject=https://j15b105.p.ssafy.io"
})
class WebPushChannelRegistrationTest {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private List<NotificationChannel> channels;

    @Test
    @DisplayName("키가 갖춰지면 PushService 빈이 등록된다")
    void pushServiceRegistered() {
        assertThat(applicationContext.getBeanNamesForType(PushService.class)).isNotEmpty();
    }

    @Test
    @DisplayName("키가 갖춰지면 웹 푸시 채널이 등록된다")
    void webPushChannelRegistered() {
        assertThat(applicationContext.getBeanNamesForType(WebPushChannel.class)).isNotEmpty();
    }

    @Test
    @DisplayName("일꾼이 채널을 이름으로 찾을 수 있다 — WEB_PUSH와 SMS 둘 다")
    void workerCanResolveBothChannelsByName() {
        assertThat(channels).extracting(NotificationChannel::name)
                .contains(WebPushChannel.WEB_PUSH, NotificationChannelSetting.SMS);
    }
}
