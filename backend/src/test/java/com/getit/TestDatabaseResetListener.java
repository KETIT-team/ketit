package com.getit;

import org.springframework.core.Ordered;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

/**
 * 컨텍스트에 {@link TestDatabase}가 있으면 테스트 메서드마다 그 앞에서 DATABASE를 비운다. {@code META-INF/spring.factories}로
 * 모든 스프링 테스트에 붙는다.
 *
 * <p><b>왜 클래스마다 부르지 않는가.</b> 정리를 클래스에 맡기면 정리하지 않는 클래스가 생긴다 — {@code @Transactional}
 * 롤백에 기대는 클래스는 테이블이 비어 있다고 가정하지만, 그 가정은 앞서 돈 클래스의 {@code @AfterEach} 정리 덕이었다.
 * 실측: 클래스마다 {@code reset()}을 부르게 바꾸자 {@code ListingApiTest}가 남긴 회원의 닉네임이
 * {@code ListingLifecycleApiTest} 8건을 {@code ux_user_nickname}으로 깨뜨렸다.
 *
 * <p><b>순서.</b> {@code DirtiesContextTestExecutionListener}(3000) 뒤, {@code TransactionalTestExecutionListener}(4000)와
 * {@code SqlScriptsTestExecutionListener}(5000) 앞이다. 다시 뜬 컨텍스트를 비우고, 테스트 트랜잭션과 {@code @Sql}이 넣는
 * 행은 건드리지 않는다. {@code @BeforeEach}는 이 리스너 뒤에 돈다.
 */
public class TestDatabaseResetListener extends AbstractTestExecutionListener {

	@Override
	public int getOrder() {
		return 3500;
	}

	@Override
	public void beforeTestMethod(TestContext testContext) {
		testContext.getApplicationContext().getBeanProvider(TestDatabase.class).ifAvailable(TestDatabase::reset);
	}
}
