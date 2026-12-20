package com.getit.account;

import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 솔라피 키가 없는 환경(로컬·테스트)에서 쓰는 대체 발송기.
 *
 * <p><b>본문은 남기지 않는다.</b> 수신 번호의 뒤 4자리와 본문 길이만 찍는다 — 발송이 시도됐는지는
 * 확인할 수 있고 내용은 새지 않는다.
 *
 * <p>실제 제공자는 {@link SolapiSmsSender}이며, 키가 설정된 환경에서만 만들어지고
 * {@code @Primary}로 이 빈을 이긴다({@link SolapiSmsSenderConfig}).
 * {@code @ConditionalOnMissingBean}만으로는 안 되는데, 그 조건은 자동설정 클래스에서만 평가
 * 순서가 보장되고 평범한 {@code @Configuration}에서는 두 빈이 함께 남을 수 있기 때문이다.
 *
 * <p>이 빈이 남아 있어야 하는 이유는 알림 채널({@link com.getit.notify.SmsChannel})이
 * {@link SmsSender}를 무조건 주입받기 때문이다. 알림 SMS는 못 나가도 웹 알림함이 원본을
 * 갖고 있으므로 조용히 물러나는 것이 옳다. 휴대전화 인증은 더 이상 이 경로를 타지 않는다 —
 * OCTOMO MO 조회({@code getit.octomo.*})로 옮겼다.
 */
@Configuration
public class SmsSenderFallbackConfig {

    private static final Logger log = LoggerFactory.getLogger(SmsSenderFallbackConfig.class);

    @Bean
    @ConditionalOnMissingBean(SmsSender.class)
    public SmsSender loggingSmsSender() {
        return new SmsSender() {
            @Override
            public SmsSendResult send(String phoneNumber, String text, String deliveryKey) {
                String masked = phoneNumber.substring(Math.max(0, phoneNumber.length() - 4));
                log.warn("SmsSender가 없어 발송을 버린다. to=****{}, {}자", masked, text.length());
                return new SmsSendResult.Accepted("logged-" + deliveryKey);
            }

            @Override
            public Optional<String> findAccepted(String phoneNumber, Instant since, String deliveryKey) {
                return Optional.empty();
            }
        };
    }
}
