package com.getit.common.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * 배경 작업 활성화.
 *
 * <p>{@code getit.scheduling.enabled=false}로 통째로 끌 수 있게 해 둔 이유는 테스트다. 통합
 * 테스트가 도는 동안 대사·만료·복구 스캔이 같은 행을 건드리면, 실패했을 때 원인이 테스트인지
 * 스케줄러인지 구분되지 않는다. 스케줄러 자체를 검증하는 테스트는 빈을 직접 만들어 부른다.
 *
 * <p>운영에서는 켜져 있어야 한다({@code matchIfMissing = true}). 대사가 돌지 않으면
 * {@code UNKNOWN} 결제가 영원히 미확정으로 남고 매물도 {@code PAYMENT_PENDING}에 갇힌다.
 *
 * <p><b>단일 인스턴스 전제다.</b> 여러 인스턴스가 뜨면 같은 배치를 동시에 집는다. 그래도
 * 이중 결제는 나지 않는다 — 모든 경로가 조건부 갱신과 제공자 멱등키를 지나기 때문이다.
 * 다만 헛일이 늘어나므로, 인스턴스를 늘릴 때는 배치 선점(임대) 방식을 먼저 넣어야 한다.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {

    /**
     * {@code @Scheduled} 전용 스레드 풀.
     *
     * <p><b>이 빈이 없으면 배경 작업이 채팅 브로커의 스레드를 빌려 쓴다.</b> STOMP 설정
     * ({@code @EnableWebSocketMessageBroker})이 {@code messageBrokerTaskScheduler}
     * (스레드 = vCPU 수)를 {@code TaskScheduler} 빈으로 등록한다. 그러면 Boot는 자기 스케줄러를
     * 만들지 않고({@code @ConditionalOnMissingBean(TaskScheduler)}), {@code @Scheduled} 17개가
     * 타입으로 찾은 그 풀에서 돈다. 토스가 느려져 대사·환불 루프가 그 몇 개 스레드를 붙잡으면
     * 알림 발송·매물 만료·가격제안 예약 만료(OFFER-RESV-003)까지 멈춘다.
     *
     * <p>이름이 {@code taskScheduler}여야 한다. 타입으로 찾은 후보가 둘이면
     * {@code ScheduledAnnotationBeanPostProcessor}가 이 이름으로 고른다.
     *
     * <p>크기 8은 외부 호출을 하는 루프(대사 4·환불 3·정산 2·매칭 2) 중 동시에 느려질 수 있는 수보다
     * 넉넉하게 잡은 값이다. 각 작업은 {@code fixedDelay}라 자기 자신과는 겹치지 않는다.
     */
    @Bean(name = "taskScheduler")
    ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(8);
        scheduler.setThreadNamePrefix("sched-");
        // 종료 때 작업이 끝나기를 기다리지 않는다(기본값). 외부 호출 도중에 끊겨도 마커가 남아 있어
        // 대사·복구 스캔이 이어받는다 — 프로세스가 죽는 경우와 같은 경로다.
        return scheduler;
    }
}
