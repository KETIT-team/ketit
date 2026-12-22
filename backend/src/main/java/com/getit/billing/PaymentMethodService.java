package com.getit.billing;

import com.getit.billing.BillingKeyGateway.CardCredentials;
import com.getit.billing.BillingKeyGateway.IssuedBillingKey;
import com.getit.billing.dto.PaymentMethodResponse;
import com.getit.billing.dto.PaymentMethodRevocationResponse;
import com.getit.billing.dto.RegisterCardRequest;
import com.getit.billing.dto.UpdatePaymentMethodRequest;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.page.Cursor;
import com.getit.common.page.CursorCodec;
import com.getit.common.page.CursorPage;
import com.getit.common.page.CursorPageRequest;
import com.getit.common.security.CurrentUserProvider;
import com.getit.common.time.Kst;
import com.getit.contract.AgentTerminationService;
import com.getit.contract.AgentTerminationService.TerminationResult;
import com.getit.contract.NotificationService;
import com.getit.contract.ProviderOutcome;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 자동결제 카드의 등록·조회·수정·해지. 계약의 정본은 docs/api/trade-api.md §2이고 규범 문장은
 * {@code AP-REG-008}이다.
 *
 * <h2>제공자 호출 전후로 트랜잭션이 갈린다</h2>
 * 이 영역은 <b>토스페이먼츠 경계</b>라 {@code financial_operation} 마커를 쓰지 않는다. 대신 행이
 * 자기 {@code provider_idempotency_key}를 들고, 재시도마다 그 값을 재사용한다(§1.7 (1)).
 *
 * <pre>
 * [TX1] payment_method 커밋 (billing_key = NULL, provider_idempotency_key 확정)
 *       ── 트랜잭션 밖 ── 빌링키 발급 1회
 * [TX2] 성공: billing_key·masked_number 기록 / 명확한 실패: REVOKED로 남김
 * </pre>
 *
 * <p>그래서 {@code ACTIVE}이면서 아직 쓸 수 없는 창구간이 실제로 존재한다(ERD §3.5). 그 구간의
 * 결제수단은 {@link PaymentMethod#isSelectable()}이 거짓이라 에이전트가 고를 수 없다.
 */
@Service
public class PaymentMethodService {

    private static final Logger log = LoggerFactory.getLogger(PaymentMethodService.class);

    private static final Pattern CARD_NUMBER = Pattern.compile("\\d{16}");

    /**
     * 토스가 돌려주는 해외 카드사 코드. <b>화이트리스트가 아니라 블랙리스트다</b> — 토스가 새
     * 국내 발급사를 추가했을 때 멀쩡한 카드를 막는 쪽이 훨씬 나쁘고, 막아야 하는 집합은
     * 이 여섯 개로 닫혀 있다. 출처는 토스 카드사 코드표.
     */
    private static final java.util.Set<String> FOREIGN_ISSUERS =
            java.util.Set.of("4V", "4M", "7A", "6D", "4J", "3C");

    private final PaymentMethodRepository paymentMethodRepository;
    private final BillingKeyGateway billingKeyGateway;
    private final AgentTerminationService agentTerminationService;
    private final PaymentInProgressReader paymentInProgressReader;
    private final SellerObligationReader sellerObligationReader;
    private final NotificationService notificationService;
    private final CurrentUserProvider currentUserProvider;
    private final CursorCodec cursorCodec;
    private final TransactionTemplate transactionTemplate;
    private final TransactionTemplate revocationTransaction;

    public PaymentMethodService(
            PaymentMethodRepository paymentMethodRepository,
            BillingKeyGateway billingKeyGateway,
            AgentTerminationService agentTerminationService,
            PaymentInProgressReader paymentInProgressReader,
            SellerObligationReader sellerObligationReader,
            NotificationService notificationService,
            CurrentUserProvider currentUserProvider,
            CursorCodec cursorCodec,
            PlatformTransactionManager transactionManager) {
        this.paymentMethodRepository = paymentMethodRepository;
        this.billingKeyGateway = billingKeyGateway;
        this.agentTerminationService = agentTerminationService;
        this.paymentInProgressReader = paymentInProgressReader;
        this.sellerObligationReader = sellerObligationReader;
        this.notificationService = notificationService;
        this.currentUserProvider = currentUserProvider;
        this.cursorCodec = cursorCodec;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        // 카드를 기다리는 동안 올라온 매물까지 봐야 하고, 회원의 카드를 범위로 잠글 때 옆 회원까지 막지 않아야 한다.
        this.revocationTransaction = new TransactionTemplate(transactionManager);
        this.revocationTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /**
     * 카드 등록. <b>같은 카드의 중복 등록은 허용되며 무해하다</b> — 카드번호를 저장하지 않으므로
     * 같은 카드인지 알 수 없고 알 필요도 없다(§2). "이미 등록된 카드" 오류는 존재하지 않는다.
     */
    public PaymentMethodResponse register(RegisterCardRequest request) {
        Long userId = currentUserProvider.requireUserId();
        String cardNumber = requireValidCard(request.cardNumber(),
                request.cardExpirationYear(), request.cardExpirationMonth());

        // TX1 — 발급 전 행. 외부 호출을 트랜잭션 밖에서 하려고 먼저 커밋한다. 응답을 잃으면 빌링키 없는 이 행이
        // 남고, 카드 원문이 없어 서버가 다시 부르지 못하므로 회원이 다시 누르면 새 행으로 발급한다.
        PaymentMethod pending = transactionTemplate.execute(status ->
                paymentMethodRepository.save(PaymentMethod.pending(
                        userId,
                        UNKNOWN_ISSUER,
                        maskedHint(cardNumber),
                        request.alias(),
                        newProviderIdempotencyKey())));

        IssuedBillingKey issued = billingKeyGateway.issue(
                pending.providerIdempotencyKey(),
                customerKeyOf(userId),
                new CardCredentials(
                        cardNumber,
                        request.cardExpirationYear(),
                        request.cardExpirationMonth(),
                        request.cardPassword(),
                        request.customerIdentityNumber()));

        return finishRegistration(pending.getId(), issued, maskedHint(cardNumber), false);
    }

    @Transactional(readOnly = true)
    public CursorPage<PaymentMethodResponse> list(PaymentMethodStatus status, CursorPageRequest page) {
        Long userId = currentUserProvider.requireUserId();
        Cursor cursor = page.cursor();

        List<PaymentMethod> found = paymentMethodRepository.findPage(
                userId,
                status,
                cursor == null ? null : cursor.createdAt(),
                cursor == null ? null : cursor.id(),
                Limit.of(page.fetchSize()));

        boolean hasNext = found.size() > page.limit();
        List<PaymentMethod> rows = hasNext ? found.subList(0, page.limit()) : found;
        List<PaymentMethodResponse> items = rows.stream().map(PaymentMethodResponse::of).toList();

        if (!hasNext) {
            return CursorPage.last(items);
        }
        PaymentMethod last = rows.get(rows.size() - 1);
        return CursorPage.of(items,
                cursorCodec.encode(new Cursor(last.getCreatedAt(), last.getId())));
    }

    /**
     * 별칭 수정 또는 카드 교체.
     *
     * <p>별칭만 바꾸는 요청은 제공자 호출이 없어 한 트랜잭션으로 끝난다. 카드 교체는 등록과
     * 같은 순서를 탄다 — <b>기존 빌링키를 고치는 제공자 API가 없어서</b> 새 키를 발급받아
     * 덮어쓴다. {@code payment_method.id}는 그대로이므로 참조하는 에이전트는 영향받지 않는다.
     */
    public PaymentMethodResponse update(Long paymentMethodId, UpdatePaymentMethodRequest request) {
        Long userId = currentUserProvider.requireUserId();
        if (request.alias() == null && !request.hasAnyCardField()) {
            throw PaymentMethodErrors.nothingToUpdate();
        }
        if (request.hasAnyCardField() && !request.hasAllCardFields()) {
            throw PaymentMethodErrors.incompleteCard();
        }
        String cardNumber = request.hasAllCardFields()
                ? requireValidCard(request.cardNumber(),
                        request.cardExpirationYear(), request.cardExpirationMonth())
                : null;

        Prepared prepared = transactionTemplate.execute(status -> {
            PaymentMethod method = requireMutable(paymentMethodId, userId, request.version());
            if (request.alias() != null) {
                method.changeAlias(request.alias());
            }
            if (cardNumber == null) {
                return new Prepared(method.getId(), null);
            }
            // 진행 중인 결제가 있으면 빌링키를 바꿀 수 없다(AP-PAY-002).
            if (paymentInProgressReader.hasInProgressPayment(method.getId())) {
                throw PaymentMethodErrors.paymentInProgress();
            }
            method.prepareReissue(newProviderIdempotencyKey());
            return new Prepared(method.getId(), method.providerIdempotencyKey());
        });

        if (prepared.providerIdempotencyKey() == null) {
            return transactionTemplate.execute(status ->
                    PaymentMethodResponse.of(load(prepared.id())));
        }

        IssuedBillingKey issued = billingKeyGateway.issue(
                prepared.providerIdempotencyKey(),
                customerKeyOf(userId),
                new CardCredentials(
                        cardNumber,
                        request.cardExpirationYear(),
                        request.cardExpirationMonth(),
                        request.cardPassword(),
                        request.customerIdentityNumber()));

        return finishRegistration(prepared.id(), issued, maskedHint(cardNumber), true);
    }

    /**
     * 해지. 순서가 계약이다({@code AC-AP-REG-008}).
     *
     * <p>연결된 {@code ACTIVE} 에이전트를 즉시 종료하고, {@code PAYMENT_PENDING}이 하나라도
     * 있으면 <b>해지를 미룬다</b> — {@code status}는 {@code ACTIVE}로 두고
     * {@code revocation_requested_at}만 남긴다. 그 값이 영속되므로 서버가 재시작해도 이어진다.
     *
     * <p>지연이 아니면 <b>{@code REVOKED}를 먼저 커밋하고</b> 빌링키 삭제를 호출한다. 삭제 호출의
     * 성패와 무관하게 사용자 관점의 해지가 성립해야 하기 때문이다 — 이미 삭제된 빌링키의 재삭제
     * 안전성이 제공자 문서로 확인되지 않았다.
     */
    public PaymentMethodRevocationResponse revoke(Long paymentMethodId, Integer version) {
        Long userId = currentUserProvider.requireUserId();

        Revoked revoked = revocationTransaction.execute(status -> {
            paymentMethodRepository.lockActiveIdsOf(userId);
            PaymentMethod method = paymentMethodRepository.findByIdForUpdate(paymentMethodId)
                    .orElseThrow(PaymentMethodErrors::notFound);
            requireOwner(method, userId);
            requireVersion(version, method);
            if (method.getStatus() == PaymentMethodStatus.REVOKED) {
                throw PaymentMethodErrors.revoked();
            }
            if (method.revocation() == Revocation.DEFERRED) {
                throw PaymentMethodErrors.revocationPending();
            }
            if (sellerObligationReader.isLastCardForOpenSale(userId, method.getId())) {
                throw PaymentMethodErrors.requiredForSale();
            }

            TerminationResult result = agentTerminationService.terminateFor(method.getId());
            if (result.hasPending()) {
                method.deferRevocation(Kst.now());
                return new Revoked(method.getId(), result, null);
            }
            return confirmRevocation(method, result);
        });

        deleteBillingKey(revoked);
        return transactionTemplate.execute(status -> PaymentMethodRevocationResponse.of(
                load(revoked.id()),
                revoked.result().terminatedAgentIds(),
                revoked.result().pendingAgentIds()));
    }

    /**
     * 미뤄 둔 해지를 끝낸다. 진행 중이던 결제가 확정된 뒤 {@link DeferredRevocationScheduler}가 부른다.
     *
     * <p>순서는 바로 해지할 때와 같다. {@code REVOKED}를 먼저 커밋하고 빌링키 삭제를 부른다. 스캔한 뒤 상태가 바뀌었을 수
     * 있어 카드를 잠그고 조건을 다시 본다 — 두 번 불려도 삭제 호출은 한 번이다.
     */
    public void finishDeferredRevocation(Long paymentMethodId) {
        Revoked revoked = transactionTemplate.execute(status -> {
            PaymentMethod method = paymentMethodRepository.findByIdForUpdate(paymentMethodId).orElseThrow();
            if (method.revocation() != Revocation.DEFERRED) {
                return null;
            }
            TerminationResult result = agentTerminationService.terminateFor(method.getId());
            return result.hasPending() ? null : confirmRevocation(method, result);
        });
        if (revoked != null) {
            deleteBillingKey(revoked);
        }
    }

    // ---- 내부 ------------------------------------------------------------

    /** 해지를 확정하고 알림을 같은 트랜잭션에 남긴다({@code AP-NOTIFY-001}). 호출자가 카드 행을 잠근 상태다. */
    private Revoked confirmRevocation(PaymentMethod method, TerminationResult result) {
        method.revoke(Kst.now());
        int ended = result.terminatedAgentIds().size();
        notificationService.notify(method.getUserId(), "PAYMENT_METHOD_REVOKED", method.getId(),
                "카드가 삭제되었습니다",
                ended == 0
                        ? "이 카드로는 더 이상 결제되지 않습니다."
                        : "이 카드로는 더 이상 결제되지 않습니다. 이 카드를 쓰던 자동구매 " + ended + "건도 종료했습니다.",
                "/my/payments");
        return new Revoked(method.getId(), result, method.providerIdempotencyKey());
    }

    private void deleteBillingKey(Revoked revoked) {
        if (revoked.providerIdempotencyKey() != null) {
            // 실패해도 사용자 응답에 영향을 주지 않는다. 감사 로그 수준으로만 남는다.
            billingKeyGateway.delete(revoked.providerIdempotencyKey(), billingKeyOf(revoked.id()));
        }
    }

    /**
     * TX2. 성공하면 쓸 수 있게 되고, 명확한 실패는 422다.
     *
     * <p>실패의 뒷정리가 <b>등록과 교체에서 다르다.</b> 등록은 한 번도 쓸 수 없었던 행이라
     * {@code REVOKED}로 남기는 것이 감사 흔적이지만, 교체는 <b>이미 쓰고 있던 결제수단</b>이라
     * 같은 짓을 하면 멀쩡하던 카드를 되돌릴 수 없는 상태로 날린다({@code REVOKED}에서 나가는
     * 전이가 없다 — ERD §5.7). 교체 실패는 아무것도 바꾸지 않고 422만 돌려준다.
     *
     * @param maskedHint 카드번호에서 만든 임시 마스킹 값. 제공자가 자기 값을 주지 않을 때만 쓴다
     * @param replacement 기존 결제수단의 카드 교체면 {@code true}, 새 등록이면 {@code false}
     */
    private PaymentMethodResponse finishRegistration(
            Long id, IssuedBillingKey issued, String maskedHint, boolean replacement) {

        if (issued.outcome() == ProviderOutcome.UNKNOWN) {
            // 원 호출을 재전송하지 않는다. 같은 멱등키로 재시도하는 것이 복구 수단이다.
            throw PaymentMethodErrors.providerResultUnknown();
        }
        if (issued.outcome() == ProviderOutcome.FAILED) {
            if (replacement) {
                // 쓰던 카드는 그대로 둔다. 교체만 일어나지 않은 것이다.
                log.info("카드 교체가 거절됐다. 기존 결제수단을 그대로 둔다. paymentMethod={}", id);
                throw PaymentMethodErrors.cardNotRegistrable();
            }
            // 흔적을 먼저 커밋하고 던진다. 같은 트랜잭션에서 던지면 REVOKED가 롤백돼
            // 감사 흔적이 사라지고, 쓸 수 없는 ACTIVE 행만 남는다(ERD §3.5).
            transactionTemplate.executeWithoutResult(status ->
                    load(id).markRegistrationFailed());
            throw PaymentMethodErrors.cardNotRegistrable();
        }
        if (FOREIGN_ISSUERS.contains(issued.issuerCode())) {
            // 빌링키는 나왔지만 이 카드로는 승인이 NOT_SUPPORTED_CARD_TYPE으로 거절된다
            // (toss-payments-contract.md §테스트 카드번호, 실측). 등록을 성공으로 남기면
            // 사용자는 결제 시점에 처음 실패를 만난다 — 여기서 끝낸다.
            log.info("국내 승인이 되지 않는 카드다. 등록을 거절한다. paymentMethod={}, issuerCode={}",
                    id, issued.issuerCode());
            // 쓸 수 없는 빌링키를 제공자에 남기지 않는다. 실패해도 사용자 응답은 같다.
            billingKeyGateway.delete(newProviderIdempotencyKey(), issued.billingKey());
            if (!replacement) {
                transactionTemplate.executeWithoutResult(status ->
                        load(id).markRegistrationFailed());
            }
            throw PaymentMethodErrors.cardNotRegistrable();
        }
        AtomicReference<ApiException> refusal = new AtomicReference<>();
        PaymentMethodResponse response = transactionTemplate.execute(status -> {
            PaymentMethod method = paymentMethodRepository.findByIdForUpdate(id).orElseThrow(PaymentMethodErrors::notFound);
            if (method.getStatus() == PaymentMethodStatus.REVOKED) {
                // 발급이 나가 있는 동안 해지됐다. 해지된 행에 새 빌링키를 적으면 아무도 지우지 않는 키가 남는다.
                refusal.set(PaymentMethodErrors.revoked());
                return null;
            }
            if (replacement && paymentInProgressReader.hasInProgressPayment(id)) {
                // 발급이 나가 있는 동안 자동구매가 옛 키로 승인을 보냈다. 지금 키를 바꾸면 응답을 잃은 승인을 다른
                // 카드로 다시 보내게 된다(AP-PAY-002). 카드 행을 잠근 뒤라 이 뒤에 시작하는 결제는 새 키를 읽는다.
                refusal.set(PaymentMethodErrors.paymentInProgress());
                return null;
            }
            String maskedNumber = issued.maskedNumber() == null
                    ? maskedHint
                    : issued.maskedNumber();
            // 발급사는 제공자만 안다. 주지 않았으면 UNKNOWN으로 남는다 — 화면은 그 값을
            // 코드 원문으로 그리며, 사용자가 신고한 값으로 메우지 않는다.
            String issuerCode = issued.issuerCode() == null || issued.issuerCode().isBlank()
                    ? method.getIssuerCode()
                    : issued.issuerCode();
            paymentMethodRepository.confirmIssue(
                    id, issued.billingKey(), maskedNumber, issuerCode, issued.cardType());
            return PaymentMethodResponse.of(load(id));
        });
        if (response == null) {
            billingKeyGateway.delete(newProviderIdempotencyKey(), issued.billingKey());
            throw refusal.get();
        }
        return response;
    }

    private PaymentMethod requireMutable(Long paymentMethodId, Long userId, Integer version) {
        PaymentMethod method = paymentMethodRepository.findById(paymentMethodId)
                .orElseThrow(PaymentMethodErrors::notFound);
        requireOwner(method, userId);
        requireVersion(version, method);
        if (method.getStatus() == PaymentMethodStatus.REVOKED) {
            throw PaymentMethodErrors.revoked();
        }
        if (method.revocation() == Revocation.DEFERRED) {
            throw PaymentMethodErrors.revocationPending();
        }
        return method;
    }

    private PaymentMethod load(Long id) {
        return paymentMethodRepository.findById(id).orElseThrow(PaymentMethodErrors::notFound);
    }

    private String billingKeyOf(Long id) {
        return transactionTemplate.execute(status -> load(id).billingKey());
    }

    /** 타인 소유는 403이다 — 존재를 은닉하는 404로 바꾸지 않는다(§1.11). */
    private static void requireOwner(PaymentMethod method, Long userId) {
        if (!method.getUserId().equals(userId)) {
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
    }

    private static void requireVersion(Integer requested, PaymentMethod method) {
        if (requested == null) {
            throw ApiException.of(ErrorCode.VERSION_REQUIRED);
        }
        if (requested != method.getVersion()) {
            throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        }
    }

    /**
     * 16자리 숫자이면서 Luhn 체크섬이 맞아야 한다.
     *
     * <p>체크섬을 여기서 보는 이유 — 형식만 보면 {@code 1111222233334444} 같은 없는 번호가
     * 등록까지 통과하고, 토스 테스트 환경은 빌링키를 내주기 때문에 사용자는 <b>결제 시점에</b>
     * 처음 실패를 만난다. 카드번호는 자기검증 가능한 값이므로 제공자에 묻기 전에 거른다.
     */
    private static String requireCardNumber(String raw) {
        if (raw == null || !CARD_NUMBER.matcher(raw).matches() || !luhnValid(raw)) {
            throw PaymentMethodErrors.cardNumberInvalid();
        }
        return raw;
    }

    /** 등록과 교체가 같은 검증을 받게 하는 한 곳. 둘 중 하나만 고치는 사고를 막는다. */
    private static String requireValidCard(String cardNumber, String year, String month) {
        String checked = requireCardNumber(cardNumber);
        requireNotExpired(year, month);
        return checked;
    }

    /**
     * 유효기간이 오늘이 속한 달보다 앞서면 거절한다. 카드는 표기된 달의 말일까지 유효하다.
     *
     * <p>{@code YY}는 2000년대로 읽는다 — 카드 유효기간에 1900년대는 없다. 형식은 Bean
     * Validation이 이미 봤으므로 여기서는 값만 비교한다.
     */
    private static void requireNotExpired(String year, String month) {
        YearMonth expiry = YearMonth.of(2000 + Integer.parseInt(year), Integer.parseInt(month));
        if (expiry.isBefore(YearMonth.from(Kst.at(Kst.now())))) {
            throw PaymentMethodErrors.cardExpired();
        }
    }

    /** ISO/IEC 7812 체크섬. 오른쪽에서 짝수 번째 자리를 두 배 하고 9를 넘으면 9를 뺀다. */
    private static boolean luhnValid(String digits) {
        int sum = 0;
        for (int i = digits.length() - 1, position = 0; i >= 0; i--, position++) {
            int digit = digits.charAt(i) - '0';
            if (position % 2 == 1) {
                digit *= 2;
                if (digit > 9) {
                    digit -= 9;
                }
            }
            sum += digit;
        }
        return sum % 10 == 0;
    }

    /**
     * 발급 전 표기. 제공자가 마스킹 번호를 주면 그 값으로 덮어쓴다.
     *
     * <p>앞 6자리와 뒤 4자리만 남긴다 — 카드번호 전체는 어디에도 저장하지 않는다(§1.8).
     */
    /** 제공자가 발급사를 알려주기 전의 값. 등록이 거절되면 이 값으로 남는다. */
    private static final String UNKNOWN_ISSUER = "UNKNOWN";

    private static String maskedHint(String cardNumber) {
        return cardNumber.substring(0, 6) + "******" + cardNumber.substring(12);
    }

    /** 제공자에게 보내는 사용자 식별자. 카드와 무관한 우리 쪽 값이다. */
    private static String customerKeyOf(Long userId) {
        // 승인 시각에 쓰는 값과 반드시 같아야 하므로 채번을 한곳에 모았다(CustomerKeys).
        // 두 곳에서 따로 만들면 규칙이 갈라지는 순간 모든 자동구매가 거절된다.
        return com.getit.contract.CustomerKeys.of(userId);
    }

    private static String newProviderIdempotencyKey() {
        return UUID.randomUUID().toString();
    }

    private record Prepared(Long id, String providerIdempotencyKey) {
    }

    private record Revoked(Long id, TerminationResult result, String providerIdempotencyKey) {
    }
}
