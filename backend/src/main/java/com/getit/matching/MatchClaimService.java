package com.getit.matching;

import com.getit.agent.Agent;
import com.getit.agent.AgentRepository;
import com.getit.agent.AgentStatus;
import com.getit.contract.ListingUnavailableEvent;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import com.getit.payment.ProviderOrderIds;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 선점 트랜잭션 하나를 담는다. 정본은 SEQ-01·02·09·10과 {@code AP-PAY-001}이다.
 *
 * <p><b>왜 {@code ListingMatchingService}와 분리했는가.</b> 트리거 하나가 후보를 여럿 훑고
 * 후보마다 트랜잭션을 새로 열어야 하는데, 같은 빈 안에서 자기 메서드를 부르면 프록시를 거치지
 * 않아 {@code @Transactional}이 <b>조용히 무시된다</b>. 그러면 후보 전체가 한 트랜잭션에 묶여
 * 매물 잠금이 쌓이고, 시퀀스가 금지한 "한 트랜잭션에서 여러 매물 잠금"이 그대로 벌어진다.
 * 경계를 빈 경계로 만들어 그 실수가 애초에 불가능하게 둔다.
 *
 * <h2>이 클래스의 순서는 바꾸면 안 된다</h2>
 * 매물 행 잠금 → 상태 확인 → 상세 매칭 → 카드 공유 잠금 → 조건부 에이전트 선점 → 매물 전이 → 결제 생성.
 * 잠금이 선점보다 앞서는 것이 {@code AP-MATCH-008}이고, 두 매처나 카드 해지가 서로 다른 순서로
 * 자원을 잡으면 데드락이 난다.
 */
@Service
public class MatchClaimService {

    private static final Logger log = LoggerFactory.getLogger(MatchClaimService.class);

    /**
     * 후보 에이전트의 조건을 한 번에 읽는 묶음. 대개 첫 묶음에서 끝나므로, 매물을 잠근 채 수천 명을
     * 한꺼번에 읽지 않는다. 훑는 <b>총 건수의 상한이 아니다</b>.
     */
    private static final int CHUNK = 200;

    private final MatchingRepository matchingRepository;
    private final AgentRepository agentRepository;
    private final PaymentRepository paymentRepository;
    private final ApplicationEventPublisher events;

    public MatchClaimService(
            MatchingRepository matchingRepository,
            AgentRepository agentRepository,
            PaymentRepository paymentRepository,
            ApplicationEventPublisher events) {

        this.matchingRepository = matchingRepository;
        this.agentRepository = agentRepository;
        this.paymentRepository = paymentRepository;
        this.events = events;
    }

    /**
     * 매물 하나를 잠그고 <b>이 에이전트</b>가 가져갈 수 있는지 본다. 에이전트 트리거가 쓴다.
     *
     * @return 성립하면 생성된 결제 id
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Long> claimForAgent(Long listingId, Long agentId, Instant now) {
        ListingRow listing = matchingRepository.lockListing(listingId).orElse(null);
        if (listing == null) {
            return Optional.empty();
        }
        Agent agent = agentRepository.findById(agentId).orElse(null);
        if (agent == null || agent.getStatus() != AgentStatus.ACTIVE
                || !MatchRules.matches(agent, listing, now)) {
            return Optional.empty();
        }
        return claim(listing, agent, now);
    }

    /**
     * 매물 하나를 <b>새 트랜잭션</b>에서 잠그고 후보 에이전트를 우선순위대로 시도한다.
     * 복구 스캔과 실패 후 재매칭이 쓴다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Long> claimBestAgentInNewTransaction(Long listingId, Instant now) {
        // 같은 빈 안이라 아래 public 메서드를 불러도 프록시를 거치지 않는다. 어차피 이 메서드의
        // REQUIRES_NEW 경계 안이므로 결과는 같지만, 그 사실에 기대지 않도록 내부 구현을 직접 부른다.
        return doClaimBestAgent(listingId, now);
    }

    /**
     * 매물 하나를 <b>호출자의 트랜잭션에 합류해</b> 잠그고 후보 에이전트를 시도한다.
     *
     * <p>BE-3의 매물 등록·수정이 자기 트랜잭션 안에서 이것을 부르면, 그 트랜잭션이 매물 행
     * 잠금을 보유한 채 매칭까지 끝낸다. 수동 구매와의 경쟁에서 자동 매칭이 항상 먼저 잠금을
     * 가지는 성질이 여기서 나온다({@code AP-MATCH-008}, SEQ-02·SEQ-09).
     *
     * <p>승인 위임은 <b>호출자가 커밋 이후에</b> 한다. 이 트랜잭션 안에서 외부 호출이 나가면
     * 매물 잠금을 쥔 채 카드사를 기다리게 된다.
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public Optional<Long> claimBestAgent(Long listingId, Instant now) {
        return doClaimBestAgent(listingId, now);
    }

    private Optional<Long> doClaimBestAgent(Long listingId, Instant now) {
        ListingRow listing = matchingRepository.lockListing(listingId).orElse(null);
        if (listing == null) {
            return Optional.empty();
        }
        int unitPrice = DutchPricer.unitPriceOf(listing, now);
        Long performanceId = matchingRepository.findPerformanceIdOfSession(listing.sessionId()).orElse(null);
        if (performanceId == null) {
            return Optional.empty();
        }
        List<Long> candidateIds = agentRepository.findCandidateIds(
                performanceId, listing.sessionId(), listing.quantity(), unitPrice);

        for (int from = 0; from < candidateIds.size(); from += CHUNK) {
            List<Long> chunk = candidateIds.subList(from, Math.min(from + CHUNK, candidateIds.size()));
            for (Agent agent : agentRepository.findByIdInOrderByCreatedAtAscIdAsc(chunk)) {
                if (!MatchRules.matches(agent, listing, now)) {
                    continue;
                }
                Optional<Long> paymentId = claim(listing, agent, now);
                if (paymentId.isPresent()) {
                    return paymentId;
                }
                // 조건부 선점이 0행이었다 — 이 에이전트만 건너뛴다. 매물은 아직 팔 수 있다(SEQ-10).
            }
        }
        // 후보 전원 탈락. 매물은 AVAILABLE로 남고 밀린 후보에게는 알림을 보내지 않는다.
        return Optional.empty();
    }

    /**
     * 선점 본체. 매물이 <b>이미 잠겨 있어야 한다.</b>
     *
     * <p>잠그지 않고 부르면 두 매처가 같은 매물에 {@code AVAILABLE → PAYMENT_PENDING}을 동시에
     * 시도한다. 조건부 전이라 한쪽은 0행을 받는데, 그때는 이미 선점한 에이전트를 되돌려야 하고
     * 그 보상 경로는 실패할 수 있다. 잠금이 그 경로 자체를 없앤다.
     */
    private Optional<Long> claim(ListingRow listing, Agent agent, Instant now) {
        matchingRepository.lockPaymentMethodForClaim(agent.getPaymentMethodId());
        if (matchingRepository.claimAgent(agent.getId(), agent.getVersion()) == 0) {
            // 다른 매물이 먼저 가져갔거나 그 사이 만료·취소·수정됐다(SEQ-10·SEQ-11). 수정된 것은 수정
            // 커밋 뒤의 탐색이나 복구 스캔이 새 조건으로 다시 본다.
            return Optional.empty();
        }
        if (matchingRepository.transitionListing(listing.id(), "AVAILABLE", "PAYMENT_PENDING") == 0) {
            matchingRepository.releaseAgent(agent.getId());
            log.warn("잠금을 보유한 채 매물 전이가 0행이었다. listing={}, agent={}", listing.id(), agent.getId());
            return Optional.empty();
        }
        // 매물이 AVAILABLE을 벗어났다. 남은 가격제안은 같은 트랜잭션에서 거절된다(OFFER-OFFER-013).
        events.publishEvent(new ListingUnavailableEvent(listing.id()));

        String deliveryMethod = MatchRules.chooseDeliveryMethod(agent, listing);
        Payment payment = paymentRepository.saveAndFlush(Payment.forAgent(
                listing.id(),
                agent.getId(),
                agent.getUserId(),
                agent.getPaymentMethodId(),
                DutchPricer.unitPriceOf(listing, now),
                agent.getQuantity(),
                MatchRules.shippingFeeFor(deliveryMethod),
                ProviderOrderIds.next()));

        log.debug("선점 성립. listing={}, agent={}, payment={}, delivery={}",
                listing.id(), agent.getId(), payment.getId(), deliveryMethod);
        return Optional.of(payment.getId());
    }
}
