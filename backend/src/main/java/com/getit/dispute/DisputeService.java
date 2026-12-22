package com.getit.dispute;

import com.getit.common.page.Cursor;
import com.getit.common.page.CursorCodec;
import com.getit.common.page.CursorPage;
import com.getit.common.page.CursorPageRequest;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.security.CurrentUserProvider;
import com.getit.contract.NotificationService;
import com.getit.contract.SellerSanctionService;
import com.getit.dispute.dto.AdminDisputeItem;
import com.getit.dispute.dto.DisputeDetailResponse;
import com.getit.dispute.dto.DisputeResponse;
import com.getit.dispute.dto.MyDisputeItem;
import com.getit.dispute.dto.OpenDisputePayload;
import com.getit.dispute.dto.ResolveDisputeRequest;
import com.getit.dispute.dto.ResolveDisputeResponse;
import com.getit.order.Order;
import com.getit.order.OrderContextReader;
import com.getit.order.OrderErrors;
import com.getit.order.OrderRepository;
import com.getit.order.OrderStatus;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import com.getit.payment.ProviderOrderIds;
import com.getit.refund.CancellationPenalty;
import com.getit.refund.CancellationPenaltyRepository;
import com.getit.refund.Refund;
import com.getit.refund.RefundCause;
import com.getit.refund.RefundRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.getit.settlement.Settlement;
import com.getit.settlement.SettlementRepository;
import com.getit.settlement.SettlementStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

/**
 * 분쟁 접수·조회·판정. 정본은 docs/api/trade-api.md §4·§5와 order-api.md §4~§6.3이다.
 *
 * <h2>여덟 번째 화살표</h2>
 * trade-api.md만 보면 {@code PAID}·{@code TICKET_SENT}에서만 분쟁을 받는 것처럼 읽히지만,
 * order-api.md §6.3이 <b>정산 이체가 아직 실행되지 않은 {@code CONFIRMED}</b>도 받도록
 * 확장한다({@code ESCROW-STATE-006}). 그 창을 실제로 열어 주는 것은 정산 이체를 공연 시작
 * +24시간까지 미루는 규칙({@code ESCROW-STATE-009})이다.
 *
 * <p>반대로 <b>이체가 이미 나갔으면 받지 않는다</b>. 판매자 계좌로 들어간 돈을 되찾을 수단이
 * 없기 때문이며, 이건 정책이 아니라 물리적 제약이다.
 *
 * <h2>접수는 외부 호출 0회다</h2>
 * 분쟁·증빙·주문 전이를 한 트랜잭션에 적고 끝난다. {@code BUYER_WON} 판정도 {@code refund}
 * 행만 만들고, 실제 카드 취소는 {@code S15P21B105-49}가 커밋 이후에 실행한다.
 */
@Service
public class DisputeService {

    private static final Logger log = LoggerFactory.getLogger(DisputeService.class);

    /** 분쟁 접수 기한. 자동확정 시각과 같다({@code AP-ORDER-003}). */
    private static final Duration DISPUTE_WINDOW = Duration.ofHours(24);

    private static final int DESCRIPTION_MAX = 1000;

    private final DisputeRepository disputeRepository;
    private final AdminDisputeQueueReader queueReader;
    private final MyDisputeReader mineReader;
    private final CursorCodec cursorCodec;
    private final DisputeEvidenceRepository evidenceRepository;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final SettlementRepository settlementRepository;
    private final RefundRepository refundRepository;
    private final CancellationPenaltyRepository penaltyRepository;
    private final OrderContextReader contextReader;
    private final EvidenceValidator evidenceValidator;
    private final EvidenceStorage evidenceStorage;
    private final CurrentUserProvider currentUserProvider;
    private final NotificationService notificationService;
    private final SellerSanctionService sellerSanctionService;

    public DisputeService(
            DisputeRepository disputeRepository,
            AdminDisputeQueueReader queueReader,
            MyDisputeReader mineReader,
            CursorCodec cursorCodec,
            DisputeEvidenceRepository evidenceRepository,
            OrderRepository orderRepository,
            PaymentRepository paymentRepository,
            SettlementRepository settlementRepository,
            RefundRepository refundRepository,
            CancellationPenaltyRepository penaltyRepository,
            OrderContextReader contextReader,
            EvidenceValidator evidenceValidator,
            EvidenceStorage evidenceStorage,
            CurrentUserProvider currentUserProvider,
            NotificationService notificationService,
            SellerSanctionService sellerSanctionService) {

        this.disputeRepository = disputeRepository;
        this.queueReader = queueReader;
        this.mineReader = mineReader;
        this.cursorCodec = cursorCodec;
        this.evidenceRepository = evidenceRepository;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.settlementRepository = settlementRepository;
        this.refundRepository = refundRepository;
        this.penaltyRepository = penaltyRepository;
        this.contextReader = contextReader;
        this.evidenceValidator = evidenceValidator;
        this.evidenceStorage = evidenceStorage;
        this.currentUserProvider = currentUserProvider;
        this.notificationService = notificationService;
        this.sellerSanctionService = sellerSanctionService;
    }

    // ---- 접수 -----------------------------------------------------------

    /** 현재 구매자가 채팅·거래 화면에서 접수한 분쟁을 최신순으로 돌려준다. */
    @Transactional(readOnly = true)
    public CursorPage<MyDisputeItem> mine(CursorPageRequest page) {
        Long buyerId = currentUserProvider.requireUserId();
        List<MyDisputeReader.Row> rows = mineReader.findMine(buyerId, page.cursor(), page.fetchSize());
        boolean hasNext = rows.size() > page.limit();
        List<MyDisputeReader.Row> items = hasNext ? rows.subList(0, page.limit()) : rows;
        List<MyDisputeItem> mapped = items.stream().map(MyDisputeReader.Row::toItem).toList();
        if (!hasNext) {
            return CursorPage.last(mapped);
        }
        MyDisputeReader.Row last = items.get(items.size() - 1);
        return CursorPage.of(mapped, cursorCodec.encode(new Cursor(last.createdAt(), last.id())));
    }

    /**
     * 분쟁 접수.
     *
     * <p>순서에 뜻이 있다 — <b>검증을 전부 끝낸 뒤에야 파일을 저장한다.</b> 통과한 것부터
     * 저장하면 뒤에서 걸렸을 때 앞의 파일들이 어느 분쟁에도 매달리지 않은 채 디스크에 남는다.
     *
     * <p><b>주문 행을 잠그고 시작한다.</b> 조기 확정한 주문은 시한 직전에 정산 이체 선점과 겹칠 수 있다. 잠그지
     * 않으면 둘 다 상대가 아직 커밋하지 않은 상태를 보고 통과해, 판매자에게 이체가 나간 주문에 분쟁이 열리고
     * {@code BUYER_WON}이 구매자에게도 환불한다({@code ESCROW-STATE-006}). 선점도 같은 행을 먼저 잠근다.
     * 잠금은 커밋까지 쥐므로 증빙 저장 시간만큼 선점이 기다린다 — 이체가 몇 초 늦는 편이 낫다.
     */
    @Transactional
    public DisputeResponse open(Long orderId, OpenDisputePayload payload, List<MultipartFile> files) {
        Long userId = currentUserProvider.requireUserId();
        Instant now = Instant.now();

        Order order = orderRepository.findWithLockById(orderId).orElseThrow(OrderErrors::orderNotFound);
        if (!order.getBuyerId().equals(userId)) {
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
        requirePayload(payload);
        requireVersion(payload.version(), order.getVersion());

        OrderContextReader.OrderContext context = contextReader.find(order.getListingId())
                .orElseThrow(OrderErrors::orderNotFound);

        requireWindowOpen(context, now);
        // 상태 검사보다 앞이다. DISPUTED 주문에는 반드시 열린 분쟁이 있으므로 여기서
        // ORDER_NOT_MUTABLE을 돌려주면 "왜 안 되는지"를 알려 주지 못한다. 둘 다 409이고
        // DISPUTE_ALREADY_OPEN 쪽이 사용자가 실제로 할 일(기다린다)을 가리킨다.
        requireNoExistingDispute(orderId);
        requireOpenableStatus(order);
        if (payload.reason() == DisputeReason.FALSE_ADJACENCY) {
            requireAdjacencyClaimable(context);
        }

        // 여기까지 통과해야 파일을 만진다.
        List<EvidenceValidator.ValidatedFile> validated = evidenceValidator.validate(files);

        Dispute dispute = disputeRepository.saveAndFlush(
                Dispute.open(orderId, payload.reason(), payload.description()));
        List<DisputeEvidence> stored = storeAll(dispute.getId(), validated);

        // DISPUTED는 자동확정 스케줄러와 정산 실행을 함께 멈춘다.
        // CONFIRMED에서 접수된 경우 이미 만들어진 settlement 행은 지우지 않고 이체만 보류한다.
        order.dispute();
        orderRepository.flush();

        notificationService.notify(order.getBuyerId(), "DISPUTE_OPENED", dispute.getId(),
                "분쟁이 접수되었습니다", "확인 후 결과를 알려 드리겠습니다.",
                disputePath(dispute.getId()));
        notificationService.notify(context.sellerId(), "DISPUTE_OPENED", dispute.getId(),
                "구매자가 분쟁을 접수했습니다", "확인이 끝날 때까지 정산이 보류됩니다.",
                disputePath(dispute.getId()));

        return DisputeResponse.of(dispute, order, stored);
    }

    /**
     * 접수 가능한 상태·시한인지.
     *
     * <p>세 코드를 나눠 던지는 이유는 사용자가 할 수 있는 다음 행동이 전부 다르기 때문이다.
     * "너무 늦었다"({@code AUTO_CONFIRM_PASSED})와 "돈이 이미 나갔다"
     * ({@code SETTLEMENT_ALREADY_TRANSFERRED})와 "이 상태에서는 안 된다"
     * ({@code ORDER_NOT_MUTABLE})는 같은 안내로 묶을 수 없다.
     */
    private static void requireWindowOpen(OrderContextReader.OrderContext context, Instant now) {
        // 시한이 무엇보다 먼저다. 지났으면 상태와 무관하게 409다(ESCROW-DISPUTE-005).
        if (!now.isBefore(context.sessionStartsAt().plus(DISPUTE_WINDOW))) {
            throw DisputeErrors.autoConfirmPassed();
        }
    }

    private void requireOpenableStatus(Order order) {
        OrderStatus status = order.getStatus();
        if (status == OrderStatus.PAID || status == OrderStatus.TICKET_SENT) {
            return;
        }
        if (status != OrderStatus.CONFIRMED) {
            throw OrderErrors.orderNotMutable();
        }
        // 여덟 번째 화살표. 이체가 아직 안 나갔을 때만 열린다. 잠그며 읽어 진행 중인 선점의 결과를 본다.
        boolean transferred = settlementRepository.findWithLockByOrderId(order.getId())
                .map(s -> s.getProviderRequestStartedAt() != null)
                .orElse(false);
        if (transferred) {
            throw DisputeErrors.settlementAlreadyTransferred();
        }
    }

    /** 주문당 분쟁은 이력을 통틀어 하나다. {@code RESOLVED}도 새 접수를 막는다. */
    private void requireNoExistingDispute(Long orderId) {
        disputeRepository.findByOrderId(orderId).ifPresent(existing -> {
            throw existing.isOpen()
                    ? DisputeErrors.disputeAlreadyOpen()
                    : DisputeErrors.disputeAlreadyResolved();
        });
    }

    /**
     * 허위 연석 분쟁의 성립 요건({@code AP-MATCH-005}).
     *
     * <p><b>좌석번호의 산술적 연속성은 검사하지 않는다.</b> 번호가 연속이 아니라는 사실만으로
     * 허위 연석을 추론하지 않는다 — 좌석 배치가 홀짝으로 나뉘는 공연장이 있어서 번호 연속성이
     * 실제 인접을 뜻하지 않는다. 매칭에서 판매자 표기를 신뢰한 것과 같은 동결 규칙이다.
     */
    private static void requireAdjacencyClaimable(OrderContextReader.OrderContext context) {
        if (!"RESERVED".equals(context.seatType()) || context.seatNumbers().size() < 2) {
            throw DisputeErrors.adjacencyNotApplicable();
        }
        if (!context.sellerAttestedAdjacent()) {
            throw DisputeErrors.adjacencyNotAttested();
        }
    }

    private List<DisputeEvidence> storeAll(
            Long disputeId, List<EvidenceValidator.ValidatedFile> validated) {

        List<String> written = new java.util.ArrayList<>(validated.size());
        // 파일은 트랜잭션이 되돌려 주지 않는다. 이 뒤의 주문 저장·알림·커밋이 실패해도 지워지게 여기서 걸어 둔다.
        // 커밋 결과를 모르면(STATUS_UNKNOWN) 분쟁이 남았을 수 있어 지우지 않는다.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    written.forEach(evidenceStorage::deleteQuietly);
                }
            }
        });
        List<DisputeEvidence> rows = new java.util.ArrayList<>(validated.size());
        for (EvidenceValidator.ValidatedFile file : validated) {
            String path = evidenceStorage.store(disputeId, file.part(), file.mimeType());
            written.add(path);
            rows.add(DisputeEvidence.of(
                    disputeId,
                    path,
                    file.fileName(),
                    file.mimeType(),
                    (int) file.part().getSize()));
        }
        return evidenceRepository.saveAll(rows);
    }

    // ---- 조회 -----------------------------------------------------------

    @Transactional(readOnly = true)
    public DisputeDetailResponse detail(Long disputeId) {
        Dispute dispute = disputeRepository.findById(disputeId)
                .orElseThrow(DisputeErrors::disputeNotFound);
        Order order = orderRepository.findById(dispute.getOrderId()).orElseThrow();
        OrderContextReader.OrderContext context = contextReader.find(order.getListingId())
                .orElseThrow(OrderErrors::orderNotFound);

        boolean admin = requireParty(order, context);
        return DisputeDetailResponse.of(
                dispute, order, context.sessionStartsAt(),
                evidenceRepository.findByDisputeIdOrderByIdAsc(disputeId), admin);
    }

    /** 다운로드할 증빙. 소유 검사는 상세 조회와 같다. */
    @Transactional(readOnly = true)
    public DisputeEvidence requireEvidence(Long disputeId, Long evidenceId) {
        Dispute dispute = disputeRepository.findById(disputeId)
                .orElseThrow(DisputeErrors::disputeNotFound);
        Order order = orderRepository.findById(dispute.getOrderId()).orElseThrow();
        requireParty(order, contextReader.find(order.getListingId())
                .orElseThrow(OrderErrors::orderNotFound));

        // 다른 분쟁의 증빙 id를 끼워 넣으면 404다. id만으로 찾지 않는 이유가 이것이다.
        return evidenceRepository.findByIdAndDisputeId(evidenceId, disputeId)
                .orElseThrow(DisputeErrors::evidenceNotFound);
    }

    /**
     * 심사 큐. 조회는 {@link AdminDisputeQueueReader}가 <b>한 번의 질의</b>로 끝낸다.
     *
     * <p>다음 페이지가 있는지 보려고 한 건 더 읽고, 그 한 건은 응답에 싣지 않는다. 총 개수를
     * 세지 않는 이유는 커서 페이지네이션의 요점이 그것이기 때문이다 — {@code COUNT(*)}는
     * 큐가 길어질수록 페이지마다 같은 비용을 다시 낸다.
     */
    @Transactional(readOnly = true)
    public CursorPage<AdminDisputeItem> queue(
            List<DisputeStatus> statuses, DisputeReason reason, CursorPageRequest page) {

        List<AdminDisputeQueueReader.QueueRow> rows =
                queueReader.findQueue(statuses, reason, page.cursor(), page.fetchSize());

        boolean hasNext = rows.size() > page.limit();
        List<AdminDisputeQueueReader.QueueRow> items =
                hasNext ? rows.subList(0, page.limit()) : rows;
        List<AdminDisputeItem> mapped = items.stream().map(AdminDisputeItem::of).toList();

        if (!hasNext) {
            return CursorPage.last(mapped);
        }
        AdminDisputeQueueReader.QueueRow last = items.get(items.size() - 1);
        return CursorPage.of(
                mapped, cursorCodec.encode(new Cursor(last.createdAt(), last.disputeId())));
    }

    // ---- 판정 -----------------------------------------------------------

    /**
     * 관리자 판정({@code ESCROW-STATE-007}).
     *
     * <p>{@code BUYER_WON}은 {@code refund}를, {@code SELLER_WON}은 {@code settlement}을 만든다.
     * <b>둘 다 행만 만들고 실행하지 않는다</b> — 카드 취소와 이체는 커밋 이후
     * {@code S15P21B105-49}가 정확히 한 번씩 실행한다.
     *
     * <p>제재는 {@code FALSE_ADJACENCY} 사유의 {@code BUYER_WON}에서만 걸린다
     * ({@code AP-ORDER-006}). 판매자 귀책 사유({@link DisputeReason#isPenalized})의 {@code BUYER_WON}은
     * 판매자 취소와 같은 {@code cancellation_penalty}를 만든다({@code ESCROW-PT-004}). 둘은 겹치지 않는다 —
     * 같은 사건에 정지와 금전 페널티를 둘 다 얹지 않는다. 페널티도 환불처럼 행만 만들고 청구는 커밋 이후
     * {@code RefundScheduler}가 한다.
     *
     * <p>{@code READ_COMMITTED}인 이유는 제재가 이전 위반 횟수를 잠금 읽기로 세기 때문이다. 기본 격리 수준이면
     * 위반이 하나도 없는 판매자에게는 빈 구간에 간격 잠금이 걸리고, <b>서로 다른</b> 판매자의 첫 위반 두 건을 동시에
     * 판정하면 서로의 INSERT를 막아 교착한다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ResolveDisputeResponse resolve(Long disputeId, ResolveDisputeRequest request) {
        Long adminId = currentUserProvider.requireUserId();
        Instant now = Instant.now();

        Dispute dispute = disputeRepository.findById(disputeId)
                .orElseThrow(DisputeErrors::disputeNotFound);
        if (!dispute.isOpen()) {
            throw DisputeErrors.disputeNotOpen();
        }
        if (request.resolution() == null) {
            throw DisputeErrors.validation("resolution", "REQUIRED", "판정 결과를 선택해 주세요.");
        }
        Order order = orderRepository.findById(dispute.getOrderId()).orElseThrow();
        if (order.getStatus() != OrderStatus.DISPUTED) {
            throw OrderErrors.orderNotMutable();
        }
        requireVersion(request.version(), dispute.getVersion());
        requireVersion(request.orderVersion(), order.getVersion());

        OrderContextReader.OrderContext context = contextReader.find(order.getListingId())
                .orElseThrow(OrderErrors::orderNotFound);

        String note = normalizeNote(request.note());
        dispute.resolve(request.resolution(), note, adminId, now);

        Refund refund = null;
        Settlement settlement = null;
        CancellationPenalty penalty = null;
        boolean transferIssued = false;
        if (request.resolution() == DisputeResolution.BUYER_WON) {
            Payment payment = paymentRepository.findById(order.getPaymentId()).orElseThrow();
            refund = createRefund(order, payment);
            transferIssued = settlementRepository.findByOrderId(order.getId())
                    .map(s -> s.getProviderRequestStartedAt() != null)
                    .orElse(false);
            if (transferIssued) {
                // 판매자에게 이미 이체를 발행했다(예전 접수·이체 경합이 남긴 조합). 환불까지 자동으로 보내면
                // 같은 거래에 돈이 두 번 나간다. 판정은 기록하되 환불은 사람이 판매자 회수와 함께 정한다.
                log.error("이체를 발행한 주문에 BUYER_WON이 내려졌다. 환불을 관리자 확인으로 넘긴다. order={}, refund={}",
                        order.getId(), refund.getId());
                refund.requireReview();
            }
            if (dispute.getReason().isPenalized()) {
                penalty = createPenalty(order, payment, context.sellerId());
            }
            terminateSettlement(order);
            order.requestRefund();
            if (dispute.getReason().isSanctionable()) {
                // 제재 판단·실행은 BE-1의 것이다. user.seller_status에 직접 쓰지 않는다.
                sellerSanctionService.recordViolation(
                        context.sellerId(), dispute.getId(), dispute.getReason().name());
            }
        } else {
            settlement = createSettlement(order, context);
            order.confirm();
        }
        orderRepository.flush();
        disputeRepository.flush();

        notifyResolution(order, context.sellerId(), dispute, penalty, transferIssued);
        return ResolveDisputeResponse.of(dispute, order, refund, settlement, penalty);
    }

    private static String normalizeNote(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        String trimmed = note.strip();
        if (trimmed.codePointCount(0, trimmed.length()) > 500) {
            throw DisputeErrors.validation("note", "TOO_LONG", "판정 메모는 500자 이하여야 합니다.");
        }
        return trimmed;
    }

    /** 판매자 취소({@code OrderService.cancel})와 같은 행이다. 금액·청구·포인트 적립 규칙이 하나다. */
    private CancellationPenalty createPenalty(Order order, Payment payment, Long sellerId) {
        return penaltyRepository.findByOrderId(order.getId())
                .orElseGet(() -> penaltyRepository.save(CancellationPenalty.requested(
                        order.getId(),
                        sellerId,
                        payment.getTotalAmount(),
                        ProviderOrderIds.nextIdempotencyKey())));
    }

    private Refund createRefund(Order order, Payment payment) {
        return refundRepository.findByOrderId(order.getId())
                .orElseGet(() -> refundRepository.save(Refund.requested(
                        order.getId(),
                        payment.getId(),
                        payment.getTotalAmount(),
                        RefundCause.DISPUTE_BUYER_WON,
                        ProviderOrderIds.nextIdempotencyKey())));
    }

    /**
     * {@code BUYER_WON}이면 이 주문의 정산을 끝낸다.
     *
     * <p>조기 구매확정({@code ESCROW-STATE-006})이 이미 {@code settlement REQUESTED}를 만들어
     * 뒀을 수 있다. 그 행을 그대로 두면 환불과 이체가 <b>둘 다</b> 나간다 — 분쟁이 {@code OPEN}인
     * 동안만 이체 스캔이 비켜 주는데, 판정하는 순간 그 분쟁은 더 이상 {@code OPEN}이 아니기
     * 때문이다. 판매자 알림도 이미 "정산이 진행되지 않습니다"라고 말하고 있다.
     *
     * <p>{@code CANCELLED} 같은 값을 새로 만들지 않는다 — 정산 상태 어휘는 동결이다(§3).
     * 이체가 일어나지 않고 끝났다는 점에서 {@code FAILED}가 그 사실 그대로다.
     *
     * <p><b>이미 이체를 발행했으면 손대지 않는다.</b> 나간 돈을 되찾을 수단이 없어
     * ({@code ESCROW-STATE-006}) 상태만 고치면 장부가 현실과 어긋난다. 그 조합은 사람이 푼다.
     * 분쟁 접수 자체가 {@code SETTLEMENT_ALREADY_TRANSFERRED}로 막히므로 정상 경로에는 없고,
     * 접수와 이체 사이의 경합으로만 생긴다.
     */
    private void terminateSettlement(Order order) {
        settlementRepository.findByOrderId(order.getId()).ifPresent(settlement -> {
            if (settlement.getStatus() != SettlementStatus.REQUESTED) {
                return;
            }
            if (settlement.getProviderRequestStartedAt() != null) {
                log.error("이체가 이미 나간 주문에 BUYER_WON이 내려졌다. 관리자 확인이 필요하다. "
                        + "order={}, settlement={}", order.getId(), settlement.getId());
                settlement.requireReview();
                return;
            }
            settlement.fail();
        });
    }

    private Settlement createSettlement(Order order, OrderContextReader.OrderContext context) {
        Long linkedAccountId = contextReader.findVerifiedAccountId(context.sellerId())
                .orElseThrow(OrderErrors::sellerAccountMissing);
        return settlementRepository.findByOrderId(order.getId())
                .orElseGet(() -> settlementRepository.save(Settlement.requested(
                        order.getId(),
                        context.sellerId(),
                        linkedAccountId,
                        order.getTotalAmount(),
                        UUID.randomUUID().toString(),
                        newInstitutionTxId())));
    }

    /** 알림 본문에 승소·패소 표현을 쓰지 않는다({@code ESCROW-STATE-007}). */
    private void notifyResolution(
            Order order, Long sellerId, Dispute dispute, CancellationPenalty penalty, boolean transferIssued) {
        boolean refunded = dispute.getResolution() == DisputeResolution.BUYER_WON;
        String title = "분쟁 확인이 끝났습니다";
        String buyerBody = !refunded
                ? "환불 요청이 받아들여지지 않아 거래가 확정되었습니다."
                : transferIssued
                // 환불이 자동으로 나가지 않는다. "전액 환불됩니다"라고 하면 며칠을 기다리게 된다.
                ? "환불이 승인되었습니다. 정산이 이미 진행된 거래라 운영팀이 확인한 뒤 환불해 드립니다."
                : "환불이 승인되어 결제하신 금액이 전액 환불됩니다.";
        String sellerBody = !refunded
                ? "거래가 확정되어 정산이 진행됩니다."
                : transferIssued
                ? "환불이 승인되었습니다. 이미 지급된 정산금은 운영팀이 확인한 뒤 따로 연락드립니다."
                : penalty == null
                ? "환불이 승인되어 정산이 진행되지 않습니다."
                // 판매자 취소와 같은 페널티다. 왜 카드에 청구가 들어오는지 여기서 말하지 않으면 알 길이 없다.
                : "환불이 승인되어 정산이 진행되지 않고, 판매자 사유로 페널티 "
                        + String.format(Locale.ROOT, "%,d", penalty.getAmount()) + "원이 등록하신 카드로 청구됩니다.";

        notificationService.notify(order.getBuyerId(), "DISPUTE_RESOLVED", dispute.getId(),
                title, buyerBody, disputePath(dispute.getId()));
        notificationService.notify(sellerId, "DISPUTE_RESOLVED", dispute.getId(), title, sellerBody,
                disputePath(dispute.getId()));
    }

    // ---- 내부 -----------------------------------------------------------

    /**
     * 당사자 또는 관리자인지 확인한다.
     *
     * @return 관리자면 {@code true}. 노출 필드가 갈리는 기준이다
     */
    private boolean requireParty(Order order, OrderContextReader.OrderContext context) {
        if (currentUserProvider.require().isAdmin()) {
            return true;
        }
        Long userId = currentUserProvider.requireUserId();
        if (order.getBuyerId().equals(userId) || context.sellerId().equals(userId)) {
            return false;
        }
        throw ApiException.of(ErrorCode.FORBIDDEN);
    }

    private static void requirePayload(OpenDisputePayload payload) {
        if (payload == null || payload.reason() == null) {
            throw DisputeErrors.validation("reason", "REQUIRED", "분쟁 사유를 선택해 주세요.");
        }
        String description = payload.description();
        if (description == null || description.isBlank() || description.length() > DESCRIPTION_MAX) {
            throw DisputeErrors.validation(
                    "description", "DESCRIPTION_INVALID", "설명을 1자 이상 1000자 이하로 입력해 주세요.");
        }
    }

    private static void requireVersion(Integer requested, int actual) {
        if (requested == null) {
            throw ApiException.of(ErrorCode.VERSION_REQUIRED);
        }
        if (requested != actual) {
            throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        }
    }

    /** SSAFY 기관거래고유번호. 요청마다 새로 채번하는 20자리다(시퀀스 §0.2). */
    private static String newInstitutionTxId() {
        StringBuilder sb = new StringBuilder(20);
        for (int i = 0; i < 20; i++) {
            sb.append(ThreadLocalRandom.current().nextInt(10));
        }
        return sb.toString();
    }

    /**
     * 분쟁 알림이 여는 화면 경로 — 분쟁 상세다.
     *
     * <p><b>주문 아래의 {@code /trade/{orderId}/dispute}가 아니다.</b> 그건 접수 폼이라, 분쟁이
     * 이미 있는 주문에서 열면 오류다(접수·판정 알림은 전부 분쟁이 생긴 뒤에 나간다). 분쟁 상세
     * ({@code GET /api/disputes/{disputeId}})는 구매자·판매자 둘 다 볼 수 있으므로 두 당사자에게
     * 같은 경로를 준다. 알림의 {@code refId}도 같은 {@code dispute.id}다.
     */
    private static String disputePath(Long disputeId) {
        return "/disputes/" + disputeId;
    }

}
