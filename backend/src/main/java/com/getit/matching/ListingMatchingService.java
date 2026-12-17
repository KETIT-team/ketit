package com.getit.matching;

import com.getit.agent.Agent;
import com.getit.agent.AgentRepository;
import com.getit.agent.AgentStatus;
import com.getit.payment.PaymentOrchestrator;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 매칭 트리거의 진입점. 정본은 SEQ-01~03·09~11과 {@code AP-MATCH-001~009}다.
 *
 * <p><b>이 클래스에는 트랜잭션이 없다.</b> 트랜잭션 경계는 전부 {@link MatchClaimService}에
 * 있고 여기서는 후보를 훑고 커밋 이후 승인을 위임하는 일만 한다. 그래야 "후보마다 별도
 * 트랜잭션", "잠금 구간 안에서 외부 호출 없음" 두 규칙이 코드 모양으로 강제된다.
 *
 * <h2>두 방향의 우선순위 축이 다르다</h2>
 * 에이전트가 생겼을 때는 <b>매물</b>을 {@code listing.created_at, id} 순으로 훑고
 * ({@code AP-MATCH-003}), 매물이 생겼을 때는 <b>에이전트</b>를 {@code agent.created_at, id}
 * 순으로 훑는다({@code AP-MATCH-002}). 각 방향에서 "먼저 온 쪽"이 다르기 때문이다.
 */
@Service
public class ListingMatchingService {

    private static final Logger log = LoggerFactory.getLogger(ListingMatchingService.class);

    private final MatchingRepository matchingRepository;
    private final AgentRepository agentRepository;
    private final MatchClaimService claimService;
    private final PaymentOrchestrator paymentOrchestrator;

    public ListingMatchingService(
            MatchingRepository matchingRepository,
            AgentRepository agentRepository,
            MatchClaimService claimService,
            PaymentOrchestrator paymentOrchestrator) {

        this.matchingRepository = matchingRepository;
        this.agentRepository = agentRepository;
        this.claimService = claimService;
        this.paymentOrchestrator = paymentOrchestrator;
    }

    /**
     * 에이전트 트리거 — 등록·수정·연장 직후 기존 매물을 훑는다(SEQ-01, {@code AP-MATCH-001}).
     *
     * <p>후보 매물을 오래된 순으로 돌며 매물마다 별도 트랜잭션으로 선점을 시도하고, 하나라도
     * 성립하면 멈춘다.
     *
     * <p><b>찾은 매물은 이 에이전트가 아니라 먼저 기다린 사람부터 산다</b>({@code AP-MATCH-003}). 매물의 값이
     * 내려간 직후처럼 아직 짝을 못 찾은 매물에는 앞사람이 있을 수 있다. 앞사람이 사 가면 이 에이전트는
     * 계속 기다리고 다음 매물은 복구 스캔이 준다 — 등록 요청 하나가 남의 카드 승인을 줄줄이 기다리지
     * 않는다.
     *
     * <p>조건이 맞는 매물만 잠근다. 후보가 수백 건이어도 등록 요청이 매물마다 트랜잭션을 열거나 남이
     * 사고 있는 매물을 기다리지 않는다. 잠근 뒤에 {@link MatchClaimService}가 같은 조건을 다시 본다.
     */
    public void matchForAgent(Long agentId) {
        Agent agent = agentRepository.findById(agentId).orElse(null);
        if (agent == null || agent.getStatus() != AgentStatus.ACTIVE) {
            return;
        }
        Instant now = Instant.now();
        List<ListingRow> candidates = matchingRepository.findCandidateListings(
                agent.getPerformanceId(), agent.getSessionId(),
                agent.getQuantity(), agent.getMaxUnitPrice());

        for (ListingRow candidate : candidates) {
            if (!MatchRules.matches(agent, candidate, now)) {
                continue;
            }
            Optional<Long> paymentId = claimService.claimBestAgentInNewTransaction(candidate.id(), now);
            if (paymentId.isPresent()) {
                // 커밋 이후다. 여기서부터 외부 호출이 나간다.
                paymentOrchestrator.authorize(paymentId.get());
                return;
            }
        }
    }

    /**
     * 매물 트리거 — 매물 하나에 대해 후보 에이전트를 훑고, 성립하면 승인까지 위임한다.
     *
     * <p>복구 스캔과 "실패 후 다음 후보"(SEQ-05)가 쓴다. 매물 등록·수정 경로는 이것을 쓰지
     * 않고 {@link MatchClaimService#claimBestAgent}를 자기 트랜잭션 안에서 직접 부른다 —
     * 그래야 등록 트랜잭션이 매물 잠금을 보유한 채 매칭까지 끝낸다({@code AP-MATCH-008}).
     */
    public void matchForListing(Long listingId) {
        Optional<Long> paymentId =
                claimService.claimBestAgentInNewTransaction(listingId, Instant.now());
        paymentId.ifPresent(paymentOrchestrator::authorize);
    }

    /**
     * 승인이 실패로 확정된 매물의 다음 후보를 찾는다(SEQ-05).
     *
     * <p>결과 트랜잭션이 <b>커밋된 뒤에</b> 부른다. 그 안에서 부르면 매물이 아직
     * {@code PAYMENT_PENDING}이라 후보가 하나도 안 잡힌다.
     *
     * <p>여기서 실패해도 이미 확정된 결제 결과를 되돌리지 않는다. 매물은 {@code AVAILABLE}
     * 이므로 복구 스캔이 다시 집는다 — 재매칭은 최선 노력이지 확정의 일부가 아니다.
     */
    public void rematchAfterFailure(Long listingId) {
        try {
            matchForListing(listingId);
        } catch (RuntimeException e) {
            log.warn("실패 후 재매칭이 실패했다. 복구 스캔이 다시 시도한다. listing={}", listingId, e);
        }
    }
}
