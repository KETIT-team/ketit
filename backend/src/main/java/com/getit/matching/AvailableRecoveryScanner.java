package com.getit.matching;

import com.getit.agent.Agent;
import com.getit.agent.AgentRepository;
import com.getit.agent.AgentStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 아직 팔리지 않은 매물을 주기적으로 다시 매칭한다. 정본은 SEQ-03과 {@code AP-MATCH-001}·
 * {@code AP-MATCH-003}이다.
 *
 * <h2>왜 필요한가</h2>
 * 즉시 트리거만으로는 두 구멍이 남는다.
 * <ul>
 *   <li>더치 매물은 <b>시간이 지나면 가격이 내려간다.</b> 등록 시점엔 아무 에이전트의 상한에도
 *       못 들었더라도 30분 뒤엔 들어온다. 그때 트리거가 되는 사건이 없다.</li>
 *   <li>즉시 트리거가 예외로 끊겼거나 서버가 그 사이에 죽었으면 그 매물은 영영 재시도되지 않는다.</li>
 * </ul>
 *
 * <p>중복 체결 걱정은 없다. 모든 경로가 같은 매물 행 잠금과 같은 조건부 선점을 지나므로,
 * 즉시 트리거와 이 스캔이 동시에 같은 매물을 집어도 하나만 성립한다(SEQ-03·SEQ-09).
 *
 * <h2>무엇을 보는가</h2>
 * 살 만한 에이전트가 있는 공연의 {@code AVAILABLE} 매물 <b>전부</b>다. 건수로 자르면 안 팔리는 오래된
 * 매물이 앞자리를 계속 차지해 그 뒤의 매물은 영영 다시 확인되지 않는다. 에이전트는 공연 하나에만
 * 걸리므로 공연별로 나눠 봐도 우선순위는 그대로다({@code AP-MATCH-003}).
 *
 * <p>먼저 잠그지 않고 맞춰 본 뒤 <b>맞는 사람이 있는 매물만</b> 잠그는 매칭을 탄다. 놓친 것이 없으면 한 건도
 * 잠그지 않으므로, 매번 전부 봐도 구매를 막지 않는다. 최종 판정은 늘 잠근 쪽이 한다.
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class AvailableRecoveryScanner {

    private static final Logger log = LoggerFactory.getLogger(AvailableRecoveryScanner.class);

    /**
     * 방금 등록된 매물은 건너뛴다. 등록 트리거가 이미 같은 일을 하고 있고, 그 트랜잭션이 아직
     * 열려 있으면 여기서 잠금을 기다리며 스캔 전체가 밀린다.
     */
    private static final Duration MIN_AGE = Duration.ofSeconds(30);

    private final AgentRepository agentRepository;
    private final MatchingRepository matchingRepository;
    private final ListingMatchingService matchingService;

    public AvailableRecoveryScanner(
            AgentRepository agentRepository,
            MatchingRepository matchingRepository,
            ListingMatchingService matchingService) {
        this.agentRepository = agentRepository;
        this.matchingRepository = matchingRepository;
        this.matchingService = matchingService;
    }

    @Scheduled(fixedDelayString = "${getit.scheduling.recovery-scan-interval:PT1M}")
    public void scan() {
        for (Long performanceId : matchingRepository.findPerformanceIdsWithCandidates()) {
            try {
                scanPerformance(performanceId);
            } catch (RuntimeException e) {
                log.warn("복구 스캔이 공연 하나를 확인하지 못했다. performance={}", performanceId, e);
            }
        }
    }

    private void scanPerformance(Long performanceId) {
        Instant now = Instant.now();
        List<ListingRow> listings = matchingRepository.findAvailableListings(performanceId, now.minus(MIN_AGE));
        if (listings.isEmpty()) {
            return;
        }
        List<Agent> waiting = new ArrayList<>(agentRepository
                .findByPerformanceIdAndStatusOrderByCreatedAtAscIdAsc(performanceId, AgentStatus.ACTIVE));
        for (ListingRow listing : listings) {
            waiting.stream()
                    .filter(agent -> MatchRules.matches(agent, listing, now))
                    .findFirst()
                    .ifPresent(agent -> {
                        // 한 사람은 매물 하나만 산다. 빼지 않으면 이 사람과 맞는 나머지 매물을 전부 잠가 본다.
                        waiting.remove(agent);
                        match(listing.id());
                    });
        }
    }

    private void match(Long listingId) {
        try {
            matchingService.matchForListing(listingId);
        } catch (RuntimeException e) {
            // 한 매물이 터져도 나머지를 계속한다. 다음 주기에 다시 집힌다.
            log.warn("복구 스캔 매칭에 실패했다. listing={}", listingId, e);
        }
    }
}
