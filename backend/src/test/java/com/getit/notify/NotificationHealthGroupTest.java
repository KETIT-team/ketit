package com.getit.notify;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 브로커 장애가 루트 health를 DOWN으로 만들지 않는다(설계 §7·§10). 거래는 아웃박스에만 쓰므로 브로커가
 * 죽어도 계속되고, 배포 게이트(Jenkinsfile)는 루트가 UP인지 본다. 브로커 상태는 {@code notify} 그룹에서 본다.
 *
 * <p>공유 브로커 컨테이너를 끄지 않고 장애를 흉내 낸다. Boot의 RabbitMQ 지표는 같은 이름
 * ({@code rabbitHealthIndicator})의 빈이 있으면 물러나므로, 항상 DOWN인 지표를 그 이름으로 넣는다.
 */
@SpringBootTest(properties = "getit.scheduling.enabled=false")
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, NotificationHealthGroupTest.BrokerDown.class})
class NotificationHealthGroupTest {

    @TestConfiguration
    static class BrokerDown {
        @Bean
        HealthIndicator rabbitHealthIndicator() {
            return () -> Health.down().withDetail("error", "주입한 장애: 브로커 없음").build();
        }
    }

    @Autowired MockMvc mvc;

    @Test
    @DisplayName("브로커가 DOWN이어도 루트 health는 200 UP이다")
    void rootStaysUpWhenBrokerIsDown() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("브로커 상태는 notify 그룹에서 503 DOWN으로 보인다")
    void notifyGroupShowsBrokerDown() throws Exception {
        mvc.perform(get("/actuator/health/notify"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"));
    }
}
