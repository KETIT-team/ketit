package com.getit.agent;

import com.getit.agent.dto.AgentPaymentSummary;
import com.getit.agent.dto.AgentResponse;
import com.getit.agent.dto.AgentStateResponse;
import com.getit.agent.dto.CreateAgentRequest;
import com.getit.agent.dto.ExtendAgentRequest;
import com.getit.agent.dto.RecreateAgentRequest;
import com.getit.agent.dto.UpdateAgentRequest;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.page.Cursor;
import com.getit.common.page.CursorCodec;
import com.getit.common.page.CursorPage;
import com.getit.common.page.CursorPageRequest;
import com.getit.common.security.CurrentUserProvider;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 자동구매 에이전트의 등록·조회·수정·연장·취소·재생성. 정본은 docs/api/trade-api.md §3이다.
 *
 * <p>이 서비스는 <b>외부 호출을 하지 않는다.</b> 제공자 호출 0회, {@code financial_operation} 0건이며
 * 등록 시 카드 한도도 조회하지 않는다({@code AP-REG-002}). 결제는 매칭이 체결된 뒤에만 일어난다.
 *
 * <p>즉시 탐색({@link AgentActivationTrigger})은 이 서비스가 걸지 않는다. 트랜잭션이 끝난 뒤
 * {@link AgentRegistrationService}가 건다. 트랜잭션 안에서 부르면 매물 행 잠금 구간에 외부 승인
 * 호출이 끼어들고, 커밋 전에 부르면 아직 없는 행을 매칭하게 된다. {@code afterCommit}도 안 된다 —
 * 그 시점에도 이 트랜잭션의 커넥션이 아직 반납되지 않았다.
 */
@Service
public class AgentService {

    private final AgentRepository agentRepository;
    private final AgentValidator validator;
    private final PaymentMethodReader paymentMethodReader;
    private final CurrentUserProvider currentUserProvider;
    private final CursorCodec cursorCodec;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;

    public AgentService(
            AgentRepository agentRepository,
            AgentValidator validator,
            PaymentMethodReader paymentMethodReader,
            CurrentUserProvider currentUserProvider,
            CursorCodec cursorCodec,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository) {
        this.agentRepository = agentRepository;
        this.validator = validator;
        this.paymentMethodReader = paymentMethodReader;
        this.currentUserProvider = currentUserProvider;
        this.cursorCodec = cursorCodec;
        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
    }

    // ---- 생성 -----------------------------------------------------------

    @Transactional
    public Long register(CreateAgentRequest request) {
        Long userId = currentUserProvider.requireUserId();
        // 트랜잭션의 첫 문장이어야 한다. requireOnePerPerformance를 보라.
        agentRepository.lockOwner(userId);
        Instant now = Instant.now();

        AgentValidator.Candidate candidate = new AgentValidator.Candidate(
                request.performanceId(),
                request.sessionId(),
                request.maxUnitPrice(),
                request.quantity(),
                request.paymentMethodId(),
                request.seatType(),
                orEmpty(request.seatGrades()),
                request.minFloor(),
                request.maxFloor(),
                orEmpty(request.zones()),
                request.minRowNo(),
                request.maxRowNo(),
                request.minFrontNumber(),
                request.maxFrontNumber(),
                Boolean.TRUE.equals(request.adjacentOnly()),
                orEmpty(request.deliveryMethods()),
                request.minSellerReviewScore(),
                toInstant(request.expiresAt()));

        validator.validate(candidate, now);
        paymentMethodReader.requireUsable(candidate.paymentMethodId());
        requireOnePerPerformance(userId, candidate.performanceId());

        // 활성화 트리거와 응답 생성은 이 트랜잭션 밖이다. AgentRegistrationService를 보라.
        return agentRepository.save(toNewAgent(userId, candidate)).getId();
    }

    @Transactional
    public Long recreate(Long sourceAgentId, RecreateAgentRequest request) {
        Long userId = currentUserProvider.requireUserId();
        // 트랜잭션의 첫 문장이어야 한다. requireOnePerPerformance를 보라.
        agentRepository.lockOwner(userId);
        Instant now = Instant.now();

        Agent source = requireOwnAgent(sourceAgentId, userId);
        // 재생성은 종결된 것만 대상이다. ACTIVE·PAYMENT_PENDING·DONE은 아무것도 만들지 않는다.
        if (!source.getStatus().isRecreatable()) {
            throw AgentErrors.agentNotRecreatable();
        }
        // 원본 하나당 재생성은 한 번뿐이다(AP-REG-007). 유니크 인덱스(ux_agent_source)가
        // 동시 요청에 대한 최종 방어선이고, 이 확인은 순차 요청을 빠르게 걸러낸다.
        if (agentRepository.existsBySourceAgentId(sourceAgentId)) {
            throw AgentErrors.agentAlreadyRecreated();
        }

        Long paymentMethodId =
                request.paymentMethodId() != null ? request.paymentMethodId() : source.getPaymentMethodId();
        Instant expiresAt = toInstant(request.expiresAt());

        // 조건은 원본에서 복사하되 만료시각과 결제수단은 새 값으로 다시 검증한다.
        validator.validate(new AgentValidator.Candidate(
                source.getPerformanceId(), source.getSessionId(), source.getMaxUnitPrice(),
                source.getQuantity(), paymentMethodId, source.getSeatType(), source.getSeatGrades(),
                source.getMinFloor(), source.getMaxFloor(), source.getZones(), source.getMinRowNo(), source.getMaxRowNo(),
                source.getMinFrontNumber(),
                source.getMaxFrontNumber(), source.isAdjacentOnly(),
                source.getDeliveryMethods(), source.getMinSellerReviewScore(), expiresAt), now);
        paymentMethodReader.requireUsable(paymentMethodId);
        // 원본은 종결 상태라 세지 않는다. 막히는 것은 같은 공연에 다른 진행 중 에이전트가 있을 때다.
        requireOnePerPerformance(userId, source.getPerformanceId());

        // 원본은 종결 상태와 version을 그대로 유지한다.
        // 유니크 인덱스(ux_agent_source)가 최종 방어선이다. 동시에 두 요청이 같은 원본으로
        // 들어오면 여기서 DataIntegrityViolationException이 터진다 — 위의 명시적 확인과
        // 같은 409로 변환해 경합과 순차 재시도가 클라이언트에게 같은 결과로 보이게 한다.
        try {
            return agentRepository.save(source.copyForRecreate(paymentMethodId, expiresAt)).getId();
        } catch (DataIntegrityViolationException e) {
            throw AgentErrors.agentAlreadyRecreated();
        }
    }

    /**
     * 활성화 트리거가 끝난 뒤 생성 응답을 다시 만든다.
     *
     * <p>즉시 탐색에서 체결이 일어났으면 상태가 {@code ACTIVE}가 아니므로, 등록 시점에 만든
     * 응답을 그대로 돌려주면 사실과 다르다(SEQ-01: "등록 응답은 즉시 탐색이 끝난 뒤 반환한다").
     */
    @Transactional(readOnly = true)
    public AgentResponse createdResponse(Long agentId) {
        Agent agent = agentRepository.findById(agentId).orElseThrow();
        return AgentResponse.created(agent, recreatedOf(agent), orderIdOf(agent),
                paymentSummaryOf(agent, AgentPaymentSummary::listItem));
    }

    /** 연장 뒤 즉시 탐색이 끝난 상태로 응답을 다시 만든다. {@link #createdResponse}와 같은 이유다. */
    @Transactional(readOnly = true)
    public AgentStateResponse extendedResponse(Long agentId) {
        return AgentStateResponse.extended(agentRepository.findById(agentId).orElseThrow());
    }

    // ---- 조회 -----------------------------------------------------------

    @Transactional(readOnly = true)
    public CursorPage<AgentResponse> list(List<AgentStatus> statuses, Long performanceId, CursorPageRequest page) {
        Long userId = currentUserProvider.requireUserId();
        Cursor cursor = page.cursor();

        List<Agent> found = agentRepository.findPage(
                userId,
                performanceId,
                statuses == null ? List.of() : statuses,
                cursor == null ? null : cursor.createdAt(),
                cursor == null ? null : cursor.id(),
                Limit.of(page.fetchSize()));

        // 한 건 더 읽어 다음 페이지 존재 여부를 판단한다. 그 한 건은 응답에 싣지 않는다.
        boolean hasNext = found.size() > page.limit();
        List<Agent> items = hasNext ? found.subList(0, page.limit()) : found;
        List<Long> ids = items.stream().map(Agent::getId).toList();
        Map<Long, AgentPaymentSummary> payments = paymentRepository.findByAgentIdIn(ids).stream()
                .collect(Collectors.toMap(Payment::getAgentId, AgentPaymentSummary::listItem));
        Map<Long, Long> orders = orderRepository.findByAgentIdIn(ids).stream()
                .collect(Collectors.toMap(Order::getAgentId, Order::getId));
        Set<Long> recreated = ids.isEmpty() ? Set.of() : Set.copyOf(agentRepository.findRecreatedSourceIds(ids));
        List<AgentResponse> mapped = items.stream()
                .map(agent -> AgentResponse.listItem(agent, payments.get(agent.getId()),
                        orders.get(agent.getId()), recreated.contains(agent.getId())))
                .toList();

        if (!hasNext) {
            return CursorPage.last(mapped);
        }
        Agent last = items.get(items.size() - 1);
        return CursorPage.of(mapped, cursorCodec.encode(new Cursor(last.getCreatedAt(), last.getId())));
    }

    @Transactional(readOnly = true)
    public AgentResponse detail(Long agentId) {
        Long userId = currentUserProvider.requireUserId();
        Agent agent = requireOwnAgent(agentId, userId);
        return AgentResponse.detail(
                agent,
                recreatedOf(agent),
                paymentMethodReader.findSummary(agent.getPaymentMethodId()).orElse(null),
                orderIdOf(agent),
                paymentSummaryOf(agent, AgentPaymentSummary::detail));
    }

    // ---- 변경 -----------------------------------------------------------

    @Transactional
    public AgentResponse update(Long agentId, UpdateAgentRequest request) {
        Long userId = currentUserProvider.requireUserId();
        Instant now = Instant.now();

        Agent agent = requireMutableAgent(agentId, userId);
        requireVersion(request.getVersion(), agent);

        // 보낸 필드만 갱신하고 나머지는 현재 값을 유지한다. 병합이 끝난 최종 상태를 검증한다.
        AgentValidator.Candidate merged = new AgentValidator.Candidate(
                agent.getPerformanceId(),
                agent.getSessionId(),
                request.hasMaxUnitPrice() ? request.getMaxUnitPrice() : agent.getMaxUnitPrice(),
                request.hasQuantity() ? request.getQuantity() : agent.getQuantity(),
                request.hasPaymentMethodId() ? request.getPaymentMethodId() : agent.getPaymentMethodId(),
                request.hasSeatType() ? request.getSeatType() : agent.getSeatType(),
                request.hasSeatGrades() ? orEmpty(request.getSeatGrades()) : agent.getSeatGrades(),
                request.hasMinFloor() ? request.getMinFloor() : agent.getMinFloor(),
                request.hasMaxFloor() ? request.getMaxFloor() : agent.getMaxFloor(),
                request.hasZones() ? orEmpty(request.getZones()) : agent.getZones(),
                request.hasMinRowNo() ? request.getMinRowNo() : agent.getMinRowNo(),
                request.hasMaxRowNo() ? request.getMaxRowNo() : agent.getMaxRowNo(),
                request.hasMinFrontNumber() ? request.getMinFrontNumber() : agent.getMinFrontNumber(),
                request.hasMaxFrontNumber() ? request.getMaxFrontNumber() : agent.getMaxFrontNumber(),
                request.hasAdjacentOnly()
                        ? Boolean.TRUE.equals(request.getAdjacentOnly()) : agent.isAdjacentOnly(),
                request.hasDeliveryMethods()
                        ? orEmpty(request.getDeliveryMethods()) : agent.getDeliveryMethods(),
                request.hasMinSellerReviewScore()
                        ? request.getMinSellerReviewScore() : agent.getMinSellerReviewScore(),
                request.hasExpiresAt() ? toInstant(request.getExpiresAt()) : agent.getExpiresAt());

        validator.validate(merged, now);
        if (request.hasPaymentMethodId()) {
            paymentMethodReader.requireUsable(merged.paymentMethodId());
        }

        agent.update(
                merged.paymentMethodId(), merged.maxUnitPrice(), merged.quantity(), merged.seatType(),
                merged.seatGrades(), merged.minFloor(), merged.maxFloor(), merged.zones(), merged.minRowNo(), merged.maxRowNo(),
                merged.minFrontNumber(),
                merged.maxFrontNumber(), merged.adjacentOnly(),
                merged.deliveryMethods(), merged.minSellerReviewScore(), merged.expiresAt(), now);

        flushForVersion();
        return AgentResponse.created(agent, recreatedOf(agent), orderIdOf(agent),
                paymentSummaryOf(agent, AgentPaymentSummary::listItem));
    }

    @Transactional
    public AgentStateResponse extend(Long agentId, ExtendAgentRequest request) {
        Long userId = currentUserProvider.requireUserId();
        Instant now = Instant.now();

        Agent agent = requireMutableAgent(agentId, userId);
        requireVersion(request.version(), agent);

        Instant expiresAt = toInstant(request.expiresAt());
        // 연장도 요청 시각을 기준으로 두 상한을 다시 본다. 원래 만료시각 기준이 아니다.
        validator.validate(new AgentValidator.Candidate(
                agent.getPerformanceId(), agent.getSessionId(), agent.getMaxUnitPrice(), agent.getQuantity(),
                agent.getPaymentMethodId(), agent.getSeatType(), agent.getSeatGrades(), agent.getMinFloor(), agent.getMaxFloor(),
                agent.getZones(), agent.getMinRowNo(), agent.getMaxRowNo(),
                agent.getMinFrontNumber(), agent.getMaxFrontNumber(),
                agent.isAdjacentOnly(), agent.getDeliveryMethods(),
                agent.getMinSellerReviewScore(), expiresAt), now);

        agent.extend(expiresAt, now);
        flushForVersion();
        return AgentStateResponse.extended(agent);
    }

    @Transactional
    public AgentStateResponse cancel(Long agentId, Integer version) {
        Long userId = currentUserProvider.requireUserId();
        Agent agent = requireMutableAgent(agentId, userId);
        requireVersion(version, agent);
        agent.cancel();
        flushForVersion();
        // 취소는 매칭을 다시 걸지 않는다. 알림도 없다.
        return AgentStateResponse.cancelled(agent);
    }

    // ---- 숨김 -----------------------------------------------------------

    /**
     * 종결된 에이전트 하나를 목록에서 숨긴다({@code AP-REG-011}).
     *
     * <p>상태·{@code version}·결제·주문·재생성 판정은 그대로다. 이미 숨긴 것을 다시 숨기면 아무것도
     * 바꾸지 않고 성공한다 — 응답을 못 받은 재시도가 오류로 보이면 안 된다.
     */
    @Transactional
    public void hide(Long agentId) {
        Long userId = currentUserProvider.requireUserId();
        Agent agent = requireOwnAgent(agentId, userId);
        if (!agent.getStatus().isHideable()) {
            throw AgentErrors.agentNotHideable();
        }
        agentRepository.hide(agentId, AgentStatus.HIDEABLE, Instant.now());
    }

    /** 본인의 종결된 에이전트를 전부 숨기고 숨긴 개수를 돌려준다. 진행 중인 것은 남는다. */
    @Transactional
    public int hideEnded() {
        Long userId = currentUserProvider.requireUserId();
        return agentRepository.hideAllEnded(userId, AgentStatus.HIDEABLE, Instant.now());
    }

    // ---- 내부 -----------------------------------------------------------

    /** 이 에이전트로 재생성한 것이 있는가. 재생성본의 숨김과 무관하다(AP-REG-007·AP-REG-011). */
    private boolean recreatedOf(Agent agent) {
        return agentRepository.existsBySourceAgentId(agent.getId());
    }

    /**
     * 변경 응답을 만들기 <b>전에</b> 강제로 플러시한다.
     *
     * <p>{@code @Version} 증가는 플러시 때 일어나므로, 그냥 두면 커밋 시점에 올라가고 응답에는
     * 옛 {@code version}이 실린다. 클라이언트는 그 값을 다음 요청의 {@code version}으로 쓰므로
     * 곧바로 409 {@code VERSION_CONFLICT}가 되는 자충수다.
     *
     * <p>덤으로, 동시 수정이 있으면 여기서 {@code OptimisticLockingFailureException}이 터져
     * 응답을 만들기 전에 409로 갈린다 — 커밋 시점에 터지면 이미 200을 쓰고 있을 수 있다.
     */
    private void flushForVersion() {
        agentRepository.flush();
    }

    /**
     * 체결된 에이전트의 주문 id. {@code DONE}이 아니면 조회하지 않는다 — {@code orderId}는
     * {@code status = DONE}일 때만 non-null이라는 것이 §3.1의 불변식이다.
     *
     * <p>{@code ux_order_agent}가 에이전트당 주문 하나를 보장하므로 이 조회는 단건이다(ERD §4.2).
     */
    private Long orderIdOf(Agent agent) {
        if (agent.getStatus() != AgentStatus.DONE) {
            return null;
        }
        return orderRepository.findByAgentId(agent.getId()).map(Order::getId).orElse(null);
    }

    /**
     * 응답에 실을 결제 요약. 결제가 아직 시작되지 않은 에이전트는 {@code null}이다(§3.1).
     *
     * <p>{@code ux_payment_agent}가 에이전트당 결제 하나를 보장하므로 단건이다(ERD §4.5).
     */
    private AgentPaymentSummary paymentSummaryOf(
            Agent agent, Function<Payment, AgentPaymentSummary> shape) {
        return paymentRepository.findByAgentId(agent.getId()).map(shape).orElse(null);
    }

    private Agent requireOwnAgent(Long agentId, Long userId) {
        return agentRepository.findByIdAndUserId(agentId, userId)
                .orElseGet(() -> {
                    // 어느 사용자에게도 없으면 404, 남의 것이면 403이다(escrow §1.2 (c)).
                    if (agentRepository.existsById(agentId)) {
                        throw ApiException.of(ErrorCode.FORBIDDEN);
                    }
                    throw AgentErrors.agentNotFound();
                });
    }

    /**
     * 한 공연에 진행 중인 에이전트는 회원당 하나다({@code AP-REG-010}).
     *
     * <p><b>경합은 회원 행 잠금이 막는다.</b> 같은 회원의 두 요청이 동시에 들어오면 둘 다 0건을
     * 세고 둘 다 INSERT할 수 있으므로, 등록·재생성 트랜잭션이 맨 앞에서 {@code user} 행을
     * {@code FOR UPDATE}로 잡는다. 뒤에 온 쪽은 앞 트랜잭션이 커밋할 때까지 기다린 뒤 센다.
     *
     * <p>잠금이 <b>첫 문장</b>이어야 하는 이유: MySQL 기본 격리수준(REPEATABLE READ)은 첫
     * 일반 SELECT에서 스냅숏을 뜬다. 결제수단 조회가 잠금보다 먼저 가면 스냅숏이 앞 트랜잭션
     * 커밋 전에 떠져, 잠금을 기다린 뒤에도 그 행이 안 보여 0건으로 센다.
     *
     * <p>멱등키 재전송은 여기까지 오지 않는다 — 인터셉터가 핸들러보다 앞에서 원 응답을
     * 재생하므로 제한에 걸리지 않는다.
     */
    private void requireOnePerPerformance(Long userId, Long performanceId) {
        if (agentRepository.countByUserIdAndPerformanceIdAndStatusIn(
                userId, performanceId, AgentStatus.IN_PROGRESS) > 0) {
            throw AgentErrors.agentAlreadyActiveForPerformance();
        }
    }

    /** {@code ACTIVE}가 아니면 어떤 상태도 바꾸지 않고 409로 끝낸다({@code AP-REG-005}). */
    private Agent requireMutableAgent(Long agentId, Long userId) {
        Agent agent = requireOwnAgent(agentId, userId);
        if (!agent.getStatus().isMutable()) {
            throw AgentErrors.agentNotMutable();
        }
        return agent;
    }

    private void requireVersion(Integer requested, Agent agent) {
        if (requested == null) {
            throw ApiException.of(ErrorCode.VERSION_REQUIRED);
        }
        if (requested != agent.getVersion()) {
            throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        }
    }

    private Agent toNewAgent(Long userId, AgentValidator.Candidate c) {
        return Agent.register(
                userId, c.paymentMethodId(), c.performanceId(), c.sessionId(), c.maxUnitPrice(),
                c.quantity(), c.seatType(), c.seatGrades(), c.minFloor(), c.maxFloor(), c.zones(),
                c.minRowNo(), c.maxRowNo(), c.minFrontNumber(), c.maxFrontNumber(),
                c.adjacentOnly(), c.deliveryMethods(), c.minSellerReviewScore(), c.expiresAt());
    }

    private static List<String> orEmpty(List<String> value) {
        return value == null ? List.of() : List.copyOf(value);
    }

    private static List<Integer> orEmptyInts(List<Integer> value) {
        return value == null ? List.of() : List.copyOf(value);
    }

    private static Instant toInstant(OffsetDateTime value) {
        return value == null ? null : value.toInstant();
    }
}
