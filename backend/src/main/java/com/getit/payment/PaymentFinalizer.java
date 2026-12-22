package com.getit.payment;

import com.getit.agent.Agent;
import com.getit.agent.AgentRepository;
import com.getit.contract.ChatRoomService;
import com.getit.contract.NotificationService;
import com.getit.contract.PointService;
import com.getit.contract.PriceOfferService;
import com.getit.matching.ListingRow;
import com.getit.matching.MatchRules;
import com.getit.matching.MatchingRepository;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 승인 결과를 <b>원자적으로</b> 확정한다. 정본은 SEQ-04·05·06·07과
 * {@code AP-PAY-003~007}이다.
 *
 * <p>성공 확정이 건드리는 상태는 넷이다 — {@code payment SUCCEEDED}, {@code order PAID},
 * {@code listing SOLD}, {@code agent DONE}. 넷이 한 트랜잭션이어야 하는 이유는, 하나라도
 * 따로 커밋되면 "돈은 받았는데 주문이 없는" 또는 "팔렸는데 매물이 다시 노출되는" 상태가
 * 실재하게 되기 때문이다.
 *
 * <p>확정 실패는 이 클래스가 처리하지 않는다. 예외를 그대로 올려 호출자가 재시도하게 하고,
 * 끝내 안 되면 카드 취소 보상으로 넘어간다(SEQ-08) — 그 보상 경로는 {@code refund}를 쓰므로
 * 자동확정·정산·환불 티켓({@code S15P21B105-49})의 몫이다.
 */
@Service
public class PaymentFinalizer {

    private static final Logger log = LoggerFactory.getLogger(PaymentFinalizer.class);

    private final PaymentRepository paymentRepository;
    private final OrderRepository orderRepository;
    private final AgentRepository agentRepository;
    private final MatchingRepository matchingRepository;
    private final NotificationService notificationService;
    private final ChatRoomService chatRoomService;
    private final PointService pointService;
    private final PriceOfferService priceOfferService;

    public PaymentFinalizer(
            PaymentRepository paymentRepository,
            OrderRepository orderRepository,
            AgentRepository agentRepository,
            MatchingRepository matchingRepository,
            NotificationService notificationService,
            ChatRoomService chatRoomService,
            PointService pointService,
            PriceOfferService priceOfferService) {

        this.paymentRepository = paymentRepository;
        this.orderRepository = orderRepository;
        this.agentRepository = agentRepository;
        this.matchingRepository = matchingRepository;
        this.notificationService = notificationService;
        this.chatRoomService = chatRoomService;
        this.pointService = pointService;
        this.priceOfferService = priceOfferService;
    }

    /**
     * 승인 발행 직전의 마커 커밋. 이 커밋 <b>직후에만</b> 승인을 발행한다({@code AP-PAY-002}).
     *
     * <p>이미 값이 있으면 그대로 둔다. 재시도가 새 키를 채번하면 제공자의 멱등 보장이 끊겨
     * 두 번째 승인이 실제로 일어난다 — 이 메서드가 멱등한 것이 그 사고를 막는 전부다.
     *
     * <p><b>키가 없는데 {@code REQUESTED}가 아니면 {@code null}이다 — 승인을 보내지 않는다.</b> 선점 뒤 오래 멈춘 수동
     * 결제는 {@link #releaseStalledHumanPayment}가 FAILED로 정리하고 매물을 다시 판다. 멈췄던 요청이 깨어나 거기에 키를
     * 붙여 승인하면 카드가 청구되고, 다른 구매자가 잡은 매물을 두고 보상 환불까지 간다(FAILED는 종결, ERD §5.3).
     * 키가 이미 있으면 상태와 무관하게 그 키를 돌려준다 — 이미 나간 승인을 같은 키로 대조하는 경로다.
     *
     * @return 승인에 실을 멱등키. 보내면 안 되는 결제면 {@code null}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public String commitIdempotencyMarker(Long paymentId) {
        // 잠그고 읽는다. 두 실행(매칭 직후 승인과 재개 스캔)이 동시에 null을 보면 각자 새 키를 채번하고, 늦게 쓴 쪽이
        // 먼저 쓴 키를 덮는다 — 그러면 승인이 서로 다른 키로 두 번 나가 제공자의 멱등 보장이 듣지 않는다.
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
        if (payment.getProviderIdempotencyKey() == null && payment.getStatus() != PaymentStatus.REQUESTED) {
            log.warn("발행 전에 이미 끝난 결제라 승인을 보내지 않는다. payment={}, status={}", paymentId, payment.getStatus());
            return null;
        }
        payment.markProviderIdempotencyKey(ProviderOrderIds.nextIdempotencyKey());
        paymentRepository.flush();
        return payment.getProviderIdempotencyKey();
    }

    /**
     * 성공 확정({@code AP-PAY-003}).
     *
     * <p>이미 확정된 결제를 다시 부르면 아무것도 하지 않는다. 대사 스케줄러와 최초 승인 경로가
     * 같은 결제를 동시에 확정하려 할 수 있어서, 재진입해도 주문이 둘이 되지 않아야 한다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long finalizeSuccess(Long paymentId, String providerPaymentKey, Instant now) {
        return finalizeSuccess(paymentId, providerPaymentKey, now, null);
    }

    /**
     * 성공 확정. 제안가 결제면 같은 트랜잭션에서 그 제안을 {@code PAID}로 옮긴다.
     *
     * @param priceOfferId 호출자가 아는 제안 번호. 대사·관리자 확정처럼 모르면 {@code null}이고,
     *                     그때는 {@link #payableOffer}가 찾는다
     * @return 생성된(또는 이미 있던) 주문 id
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long finalizeSuccess(Long paymentId, String providerPaymentKey, Instant now, Long priceOfferId) {
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
        if (payment.getStatus() == PaymentStatus.SUCCEEDED || payment.getStatus() == PaymentStatus.CANCELLED) {
            // 이미 확정했다. CANCELLED는 성공한 뒤 환불로 상쇄된 결제라 같은 승인의 재생이 와도 할 일이 없다.
            return orderRepository.findByPaymentId(paymentId).map(Order::getId).orElse(null);
        }
        if (payment.getStatus() == PaymentStatus.FAILED) {
            // 실패 확정이 매물을 이미 다시 팔았다. 여기서 주문을 만들면 남의 손에 갈 수 있는 매물에 주문이 붙는다.
            // 던지면 호출자가 보상 환불로 상쇄한다(AP-PAY-008) — 돈은 나갔으므로 조용히 넘어가지 않는다.
            throw new IllegalStateException("실패로 끝난 결제에 승인이 도착했다. payment=" + paymentId);
        }
        payment.succeed(providerPaymentKey);
        if (payment.getPointsUsed() > 0) {
            // 주문 INSERT보다 앞이어야 한다. 순서가 바뀌면 같은 구매자의 동시 결제가 교착한다.
            pointService.lockBalance(payment.getBuyerId());
        }

        // 매물 행은 한 번만 읽어 주문 생성과 판매 알림이 나눠 쓴다. SOLD로 옮기기 전에 읽지만
        // 여기서 보는 값(판매자·더치 파라미터·거래방식)은 상태와 무관하다.
        Optional<ListingRow> listing = matchingRepository.findListing(payment.getListingId());

        Order order = orderRepository.findByPaymentId(paymentId)
                .orElseGet(() -> createOrderWithChatRoom(payment, listing));

        // 조건부 전이다. 잠금 밖에서 부르므로 이것이 유일한 방어선이다 — 옮기지 못했으면 매물이 이 결제를 기다리고
        // 있지 않다는 뜻이라 주문을 되돌리고 보상으로 넘긴다(AP-PAY-003: 매물 하나에 주문 하나).
        if (matchingRepository.transitionListing(payment.getListingId(), "PAYMENT_PENDING", "SOLD") != 1) {
            throw new IllegalStateException("매물이 결제 대기 상태가 아니다. payment=" + paymentId
                    + ", listing=" + payment.getListingId());
        }
        if (payment.getAgentId() != null) {
            matchingRepository.finishAgent(payment.getAgentId(), "DONE");
        }
        payableOffer(payment, priceOfferId).ifPresent(priceOfferService::markPaid);
        // 포인트 차감은 성공 확정 시점이다. 실패·미확정에서는 건드리지 않는다(ESCROW-PT-005).
        if (payment.getPointsUsed() > 0) {
            pointService.redeem(payment.getBuyerId(), payment.getPointsUsed(), order.getId());
        }

        notificationService.notify(
                payment.getBuyerId(), "PURCHASE_DONE", order.getId(),
                "결제가 완료되었습니다",
                "주문이 생성되었습니다. 주문 상세에서 거래방식과 금액을 확인해 주세요.",
                "/trade/" + order.getId());
        listing.ifPresentOrElse(
                row -> notifySale(row, payment, order),
                () -> log.warn("판매 알림을 건너뛴다. 매물을 찾지 못했다. payment={}, listing={}",
                        paymentId, payment.getListingId()));
        log.info("승인 확정. payment={}, order={}, listing={}", paymentId, order.getId(), payment.getListingId());
        return order.getId();
    }

    /**
     * 이 결제로 체결된 가격제안({@code OFFER-RESV-007}).
     *
     * <p>결제 행에는 제안 번호가 없다. 결제 요청 안에서 확정하면 호출자가 알려 주지만, 응답을 잃어
     * 나중에 대사나 관리자가 확정하면 아무도 모른다. 찾지 않고 넘어가면 주문은 생겼는데 제안은
     * {@code ACCEPTED}로 남고, 만료 정리가 그것을 {@code EXPIRED}로 닫아 버린다.
     */
    private Optional<Long> payableOffer(Payment payment, Long priceOfferId) {
        if (priceOfferId != null) {
            return Optional.of(priceOfferId);
        }
        if (payment.getAgentId() != null) {
            return Optional.empty();
        }
        return priceOfferService.findAccepted(
                payment.getListingId(), payment.getBuyerId(), payment.getUnitPrice());
    }

    /**
     * 판매 알림({@code AP-NOTIFY-004}).
     *
     * <p>구매 경로를 가리지 않고 판매자에게 한 건 나간다 — 다음 행동인 티켓 전달이 판매자
     * 몫인데, 주문 생성은 판매자가 어디서도 관측할 수 없는 사건이기 때문이다. 자동구매는
     * 판매자가 구매자와 말을 섞은 적조차 없어 더 그렇다.
     *
     * <p>본문에 체결 금액을 적는 이유는 더치 매물 때문이다. 하락가는 시각의 함수라 판매자도
     * 얼마에 팔렸는지 모른다. 계산하지 않고 {@code payment}에 찍힌 스냅샷을 그대로 쓴다 —
     * 여기서 다시 계산하면 이미 청구된 금액과 다른 값을 알릴 수 있다.
     */
    private void notifySale(ListingRow listing, Payment payment, Order order) {
        String what = listing.isDutch() ? "더치옥션 매물이 " : "매물이 ";
        notificationService.notify(
                listing.sellerId(), "SALE_DONE", order.getId(),
                "티켓이 판매되었습니다",
                what + money(payment.getTotalAmount()) + "원에 판매되었습니다. "
                        + "주문 상세에서 거래방식을 확인하고 티켓을 전달해 주세요.",
                "/trade/" + order.getId());
    }

    /**
     * 알림 본문에 넣을 금액. 천단위를 끊는다.
     *
     * <p>서버가 만드는 문구에 금액이 들어가는 첫 자리라 따를 관례가 없었다. 화면은
     * {@code toLocaleString('ko-KR')}으로 {@code 200,000원}을 찍으므로 여기서도 같게 맞춘다 —
     * 이 알림의 값어치가 판매자에게 체결가를 알리는 데 있는데, 자릿수를 눈으로 세게 하면
     * 그 값어치가 깎인다. 로캘에 기대지 않는다. 구분자는 문구의 일부이지 표시 설정이 아니다.
     */
    private static String money(int amount) {
        return String.format(Locale.ROOT, "%,d", amount);
    }

    /**
     * 주문과 채팅방을 <b>같은 트랜잭션에서</b> 만든다({@code OFFER-CHAT-001}).
     *
     * <p>방은 주문 생성 시점에만 만들어지고 주문마다 반드시 하나 있어야 한다 — 분쟁 증빙이
     * 그 방을 참조하기 때문이다({@code ESCROW-DISPUTE-004}). 체결이 롤백되면 방도 함께 롤백된다.
     *
     * <p>{@code chat_room}에 직접 INSERT 하지 않는다. 그 테이블의 쓰기 소유자는 BE-3이고,
     * 여기서는 {@link com.getit.contract.ChatRoomService} 접점으로만 연다.
     */
    private Order createOrderWithChatRoom(Payment payment, Optional<ListingRow> listing) {
        Order order = orderRepository.save(buildOrder(payment, listing));
        chatRoomService.openForOrder(order.getId(), order.getListingId(), order.getBuyerId());
        return order;
    }

    /**
     * 명확한 거절({@code AP-PAY-004}).
     *
     * <p>매물을 즉시 재공개하고 에이전트를 종결한다. 다른 카드로 차례차례 다시 승인하지
     * <b>않는다</b> — 재시도는 사용자가 부르는 재생성뿐이다({@code AP-REG-007}).
     *
     * @return 다음 후보를 찾아야 할 매물 id. 커밋 이후에 재매칭한다. 판매자가 정지돼 되팔 수 없으면 {@code null}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long finalizeFailure(Long paymentId) {
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
        if (payment.getStatus().isTerminal()) {
            return payment.getListingId();
        }
        payment.fail();
        boolean resold = matchingRepository.returnToSale(payment.getListingId(), payment.getId());
        if (payment.getAgentId() != null) {
            matchingRepository.finishAgent(payment.getAgentId(), "PAYMENT_FAILED");
        }

        if (payment.getAgentId() == null) {
            // 사람이 산 결제다. 등록한 적 없는 자동구매가 끝났다고 알리지 않는다.
            notifyPurchaseAbandoned(payment, "결제가 승인되지 않아 취소했습니다.", resold);
            return resold ? payment.getListingId() : null;
        }
        // 상태와 다음 행동만 담는다. 제공자 코드는 노출하지 않는다(AP-NOTIFY-003).
        notificationService.notify(
                payment.getBuyerId(), "AUTO_PURCHASE_PAYMENT_FAILED", payment.getAgentId(),
                "자동구매 결제가 실패했습니다",
                "결제가 승인되지 않아 자동구매가 종료되었습니다. 같은 조건으로 다시 등록할 수 있습니다.",
                // 위에서 이미 에이전트를 PAYMENT_FAILED로 종결했다 — 지난 자동구매 탭이다.
                agentPath(payment.getAgentId(), true));
        return resold ? payment.getListingId() : null;
    }

    /**
     * 관리자 판정({@code AP-REC-001}). 결제를 잠근 채 아직 확인 대기인지 다시 보고 확정한다.
     *
     * <p>{@link #finalizeSuccess}와 {@link #finalizeFailure}는 재진입하면 조용히 넘어간다. 대사와 승인 경로가 겹칠
     * 때는 맞지만 관리자 둘이 반대로 누르면 늦은 쪽도 200을 받아, 반대로 끝난 결제를 자기 판정대로 됐다고 안다.
     *
     * <p>자기 트랜잭션을 열지 않고 {@code AdminDecisionTransactions}에 얹힌다. 따로 커밋하면 판정 기록과 갈라진다.
     *
     * @return 이 판정이 적용됐으면 그 결과, 다른 쪽이 먼저 확정했으면 빈 값
     */
    @Transactional
    public Optional<AdminDecision> decideByAdmin(Long paymentId, boolean succeeded, Instant now) {
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
        if (payment.getStatus() != PaymentStatus.REVIEW_REQUIRED) {
            return Optional.empty();
        }
        // 같은 클래스의 메서드라 새 트랜잭션을 열지 않는다. 위의 잠금을 쥔 채 확정해야 하므로 그래야 맞다.
        return Optional.of(succeeded
                ? new AdminDecision(finalizeSuccess(paymentId, null, now, null), null)
                : new AdminDecision(null, finalizeFailure(paymentId)));
    }

    /**
     * 적용된 관리자 판정.
     *
     * @param orderId          성공이면 생긴 주문
     * @param rematchListingId 실패면 커밋 뒤 다음 후보를 찾을 매물. 되팔 수 없으면 {@code null}
     */
    public record AdminDecision(Long orderId, Long rematchListingId) {
    }

    /**
     * 승인을 발행하기 전에 멈춘 수동·제안 결제를 풀어 준다({@code ESCROW-BUY-006}).
     *
     * <p>{@link #finalizeFailure}와 결과는 같지만 두 가지가 다르다. 종결할 에이전트가 없고,
     * 알림이 자동구매 문구가 아니다 — 자기가 등록하지도 않은 자동구매가 끝났다는 안내를
     * 받으면 그게 더 혼란스럽다.
     *
     * <p>세 조건을 여기서 다시 확인한다. 스케줄러가 집은 시점과 이 트랜잭션 사이에 정상
     * 요청이 승인을 발행했을 수 있고, 그 경우 건드리면 <b>청구된 결제를 실패로 적게 된다.</b>
     *
     * @return 풀린 매물 id. 조건을 벗어난 결제였으면 {@code null}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long releaseStalledHumanPayment(Long paymentId) {
        // 잠그고 읽어야 세 조건 재확인이 의미가 있다. 평범한 조회는 같은 순간 커밋된 마커를 못 보고, 그 판단으로
        // FAILED와 키 NULL을 덮어써 승인이 나간 결제를 청구 없는 실패로 만든다.
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
        if (payment.getStatus() != PaymentStatus.REQUESTED
                || payment.getProviderIdempotencyKey() != null
                || payment.getAgentId() != null) {
            return null;
        }
        payment.fail();
        boolean resold = matchingRepository.returnToSale(payment.getListingId(), payment.getId());

        notifyPurchaseAbandoned(payment, "결제가 중단되어 취소했습니다.", resold);
        log.info("멈춘 수동 결제를 정리했다. payment={}, listing={}", paymentId, payment.getListingId());
        return payment.getListingId();
    }

    /** 청구 없이 끝난 수동·제안 결제. 구매자가 다시 시도할 자리는 그 매물이다. */
    private void notifyPurchaseAbandoned(Payment payment, String reason, boolean resold) {
        notificationService.notify(
                payment.getBuyerId(), "PURCHASE_ABANDONED", payment.getListingId(),
                "결제가 완료되지 않았습니다",
                reason + (resold
                        ? " 청구된 금액은 없으며 같은 매물을 다시 구매할 수 있습니다."
                        : " 청구된 금액은 없습니다."),
                "/tickets/" + payment.getListingId());
    }

    /**
     * 미확정 기록({@code AP-PAY-005}).
     *
     * <p><b>매물과 에이전트를 건드리지 않는 것</b>이 핵심이다. 승인이 실제로 성공했을 수 있으므로
     * 매물을 다시 팔면 이중 판매가 된다. 확정 전에는 알림도 보내지 않는다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markUnknown(Long paymentId, Instant now) {
        // 잠그고 읽는다. 평범한 조회는 성공 확정이 커밋되기 직전의 REQUESTED를 보여 주고, 이 트랜잭션은 그
        // 판단으로 커밋된 SUCCEEDED 위에 UNKNOWN을 쓴다 — 엔터티 전체를 쓰므로 승인 키까지 지워진다.
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
        if (payment.getStatus().isTerminal()) {
            return;
        }
        payment.markUnknown(now);
    }

    /**
     * 사람이 기다리는 경로의 미확정 처리(§4.3, {@code ESCROW-BUY-005}).
     *
     * <p>자동구매와 다르다. 자동구매는 {@code UNKNOWN}으로 두고 대사 스케줄러가 나중에 집지만,
     * 수동·제안 결제는 <b>같은 트랜잭션에서 곧바로</b> {@code REVIEW_REQUIRED}까지 옮긴다.
     * 그래야 그 커밋 이후에 만드는 202 응답이 {@code AWAITING_RESULT}가 아니라 이미 전이된
     * {@code UNDER_REVIEW}를 실을 수 있다 — 사용자가 화면에서 보는 상태와 DB가 어긋나지 않는다.
     *
     * <p>{@code unknown_since}는 기록하되 조회 일정은 잡지 않는다. 매물은 {@code PAYMENT_PENDING}에
     * 머물러 재판매되지 않는다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markUnderReview(Long paymentId, Instant now) {
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();  // markUnknown과 같은 이유
        if (payment.getStatus().isTerminal()) {
            return;
        }
        payment.markUnknown(now);
        payment.requireReview();
        notifyPurchaseUnderReview(payment);
    }

    /**
     * 경로는 매물이 아니라 그 결제의 상태 화면이다. 매물 화면은 "결제 진행 중이라 구매할 수 없어요"라
     * 정작 그 결제를 한 사람에게 아무것도 말하지 않는다. refId는 예전대로 매물이다 — 경로가 없는 옛 알림은
     * 화면이 refId로 매물을 연다.
     */
    private void notifyPurchaseUnderReview(Payment payment) {
        notificationService.notify(
                payment.getBuyerId(), "PURCHASE_REVIEW_REQUIRED", payment.getListingId(),
                "결제 결과를 확인하고 있습니다",
                "결제 결과 확인이 끝나는 대로 안내해 드리겠습니다.",
                "/payments/" + payment.getId());
    }

    /**
     * 관리자 보류({@code AP-PAY-007}).
     *
     * <p>상태가 바뀌는 것은 {@code payment} 하나뿐이다. 매물·에이전트는 {@code PAYMENT_PENDING}에
     * 머물고, 새 멱등키로 재승인하지 않는다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markReviewRequired(Long paymentId) {
        Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
        if (payment.getStatus().isTerminal()) {
            return;
        }
        payment.requireReview();
        if (payment.getAgentId() == null) {
            notifyPurchaseUnderReview(payment);
            return;
        }
        notificationService.notify(
                payment.getBuyerId(), "AUTO_PURCHASE_REVIEW_REQUIRED", payment.getAgentId(),
                "결제 결과를 확인하고 있습니다",
                "결제 결과 확인이 끝나는 대로 안내해 드리겠습니다.",
                // 에이전트를 종결하지 않는다 — 아직 진행 중 탭에 있다.
                agentPath(payment.getAgentId(), false));
    }

    /**
     * 주문 행을 만든다.
     *
     * <p>거래방식과 금액은 모두 <b>결제 스냅샷을 쓴다</b>({@code ESCROW-AMT-001}). 돈은 이미 그
     * 금액으로 승인됐으므로, 거래방식이 다른 배송비를 가리키면 그건 규칙이 갈라졌다는 신호이지
     * 금액을 고칠 근거가 아니다.
     */
    private Order buildOrder(Payment payment, Optional<ListingRow> listing) {
        String deliveryMethod = resolveDeliveryMethod(payment, listing);
        if (MatchRules.shippingFeeFor(deliveryMethod) != payment.getShippingFee()) {
            log.warn("거래방식의 배송비가 결제 스냅샷과 다르다. 스냅샷을 따른다. payment={}, delivery={}",
                    payment.getId(), deliveryMethod);
        }
        return Order.paid(
                payment.getId(),
                payment.getListingId(),
                payment.getBuyerId(),
                payment.getAgentId(),
                payment.getUnitPrice(),
                payment.getQuantity(),
                payment.getShippingFee(),
                payment.getTotalAmount(),
                deliveryMethod);
    }

    private String resolveDeliveryMethod(Payment payment, Optional<ListingRow> listing) {
        if (payment.getDeliveryMethod() != null) {
            return payment.getDeliveryMethod();
        }
        // V27 전에 시작해 아직 확정되지 않은 결제다. 자동구매는 같은 규칙으로 다시 고를 수 있다.
        Optional<Agent> agent = payment.getAgentId() == null
                ? Optional.empty()
                : agentRepository.findById(payment.getAgentId());

        if (listing.isPresent() && agent.isPresent()) {
            return MatchRules.chooseDeliveryMethod(agent.get(), listing.get());
        }
        // 사람이 고른 값은 남아 있지 않다. 배송 여부만 남긴다 — 잘못된 구체값보다 보수적인 값이 낫다.
        return payment.getShippingFee() > 0 ? "SHIPPING" : "OTHER";
    }

    /**
     * 자동구매 화면 경로. <b>수동구매 결제는 에이전트가 없어 {@code null}이다</b> —
     * 그때는 SMS에 링크를 넣지 않는다({@code AP-NOTIFY-001}).
     *
     * <p>목록 화면은 진행 중·지난 자동구매 두 탭으로 갈린다. {@code /reverse/{id}}는 목업
     * 빌드에만 있는 라우트라 배포본에서 404가 났다(실측 2026-09-22) — 상세 화면은 없고
     * 목록이 유일한 착지점이다({@code frontend/src/App.tsx}).
     *
     * @param ended 이 알림 시점에 에이전트가 이미 종결됐으면 {@code true}(지난 자동구매 탭).
     *              아직 진행 중이면 {@code false} — 기본 경로가 진행 중 탭을 연다
     */
    private static String agentPath(Long agentId, boolean ended) {
        return agentId == null ? null : ended ? "/my/purchases?tab=agents&sub=ended" : "/my/purchases?tab=agents";
    }

}
