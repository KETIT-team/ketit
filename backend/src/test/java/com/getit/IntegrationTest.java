package com.getit;

import com.getit.account.SmsSender;
import com.getit.account.StubOctomoConfig;
import com.getit.contract.AccountAuthGateway;
import com.getit.notify.NotificationDeliveryRepository;
import com.getit.search.OpenAiEmbeddingClient;
import com.getit.search.OpenAiSearchClient;
import com.getit.search.SearchChatRateLimit;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 통합 테스트의 공용 설정. 이것만 붙인 클래스들은 스프링 컨텍스트 하나를 같이 쓴다.
 *
 * <p><b>왜.</b> 스프링은 설정 조합(목·프로퍼티·import)마다 컨텍스트를 따로 띄운다. 클래스마다 조합이 조금씩 달라
 * CI 잡마다 컨텍스트가 17~19개 떴고, 첫 컨텍스트를 빼고도 하나에 2.5~3.5초씩 들었다 — notify-account 잡은 테스트
 * 클래스 시간 128초 중 94초가 컨텍스트 기동이었다(2026-12-19 PR #20 CI).
 *
 * <p><b>목을 여기 모은 이유.</b> 아래 빈은 외부 제공자로 나가는 입구이거나(문자·계좌 인증·OpenAI), 테스트가 호출 수를
 * 세려고 바꿔 두는 한도 검사이거나, 감시만 하고 동작은 그대로인 스파이다. 테스트가 스텁하지 않으면 쓰이지 않으므로 모든 클래스에 붙여도 결과가 같다. 목·스파이는 테스트마다 초기화된다.
 * 필요한 클래스는 {@code @Autowired}로 받아 스텁한다. 실제 빈이 필요한 테스트(예: 환경 변수 이름을 확인하는
 * {@code SolapiEnvVarNameTest})는 이것을 쓰지 않는다.
 *
 * <p>스케줄러는 끈다. 켜야 하는 테스트(큐 소비자·릴레이)는 따로 설정한다. 사용자 이미지는 저장소 안
 * ({@code ./data/user-images})이 아니라 임시 디렉터리에 쓴다.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubOctomoConfig.class})
@TestPropertySource(properties = {
		"getit.scheduling.enabled=false",
		"getit.search.synopsis-embedding.batch-size=1000",
		"app.user.image-dir=${java.io.tmpdir}/getit-test-user-images"
})
@MockitoBean(types = {SmsSender.class, AccountAuthGateway.class, OpenAiSearchClient.class, OpenAiEmbeddingClient.class,
		SearchChatRateLimit.class})
@MockitoSpyBean(types = {NotificationDeliveryRepository.class, JdbcClient.class})
public @interface IntegrationTest {
}
