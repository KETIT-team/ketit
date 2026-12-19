package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

/**
 * 솔라피 키의 <b>환경 변수 이름</b>을 고정한다. 계약은 {@code backend/.env.example}이다.
 *
 * <p>프로퍼티 이름(`getit.sms.solapi.api-key`)으로 키를 넣으면 이 경로를 못 잡는다. 실제 로컬 실행은 {@code .env} → {@code build.gradle}의
 * {@code bootRun} → <b>환경 변수</b> → 스프링의 느슨한 바인딩을 거치고, 이름이 한 토막만
 * 어긋나도 조용히 대체 발송기가 남는다. 실제로 세 곳에 세 가지 이름이 적혀 있었다.
 *
 * <p>그래서 {@link SystemEnvironmentPropertySource}로 진짜 환경 변수와 같은 경로를 태운다 —
 * 이름을 대문자·언더스코어에서 프로퍼티로 잇는 로직이 그 클래스 안에 있기 때문이다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
@ContextConfiguration(initializers = SolapiEnvVarNameTest.EnvVarInitializer.class)
class SolapiEnvVarNameTest {

    @Autowired
    private SmsSender smsSender;

    @Test
    @DisplayName("GETIT_SMS_SOLAPI_* 환경 변수로 솔라피 발송기가 켜진다 (.env.example)")
    void envVarNamesBindSolapiSender() {
        assertThat(smsSender).isInstanceOf(SolapiSmsSender.class);
    }

    /** 진짜 환경 변수와 같은 종류의 프로퍼티 소스를 최우선으로 끼운다. */
    static class EnvVarInitializer
            implements ApplicationContextInitializer<ConfigurableApplicationContext> {

        @Override
        public void initialize(ConfigurableApplicationContext context) {
            context.getEnvironment().getPropertySources().addFirst(
                    new SystemEnvironmentPropertySource("test-env", Map.of(
                            "GETIT_SMS_SOLAPI_API_KEY", "NCSTEST0000000000",
                            "GETIT_SMS_SOLAPI_API_SECRET", "SECRET00000000000000000000000000",
                            "GETIT_SMS_SOLAPI_SENDER", "01000000000")));
        }
    }
}
