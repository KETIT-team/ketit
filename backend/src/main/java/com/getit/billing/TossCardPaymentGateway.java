package com.getit.billing;

import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ProviderOutcome;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * 토스페이먼츠 카드 승인·확정·취소·조회. 계약은
 * docs/integrations/toss-payments-contract.md이고 분류 규칙은 trade-api.md §4.3이다.
 *
 * <p>{@link TossBillingKeyGateway}와 같은 Basic 인증, 같은 {@code baseUrl}을 쓴다. 빌링키 발급·삭제는
 * 그쪽, 돈이 움직이는 네 호출은 여기다.
 *
 * <h2>분류는 구현 재량이 아니다</h2>
 * §4.3의 표를 그대로 옮긴다.
 * <ul>
 *   <li><b>2xx이고 {@code status = DONE}</b> → {@link ProviderOutcome#SUCCEEDED}</li>
 *   <li><b>{@link TossDeclineCodes}에 적힌 거절 코드</b> → {@link ProviderOutcome#FAILED}</li>
 *   <li><b>그 밖 전부</b>(목록에 없는 4xx·5xx·타임아웃·연결 실패·본문 파싱 실패) →
 *       {@link ProviderOutcome#UNKNOWN}</li>
 * </ul>
 *
 * <p><b>기본값이 {@code UNKNOWN}이고 {@code FAILED}가 아니다.</b> 두 오분류의 비용이 대칭이
 * 아니기 때문이다 — 실제로는 성공한 건을 {@code FAILED}로 적으면 매물이 즉시 풀려 다른
 * 사람에게 팔리고, 그건 되돌릴 수 없다. 반대는 재시도나 관리자 대사로 정확히 확정된다.
 *
 * <h2>멱등키를 이 클래스가 만들지 않는다</h2>
 * 호출자가 <b>커밋해 둔</b> 값을 받아 헤더에 그대로 싣는다. 여기서 채번하면 재시도가 새 키를
 * 쓰게 되고 두 번째 청구가 실제로 일어난다.
 */
public class TossCardPaymentGateway implements CardPaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(TossCardPaymentGateway.class);

    private static final String BILLING_APPROVE_PATH = "/v1/billing/{billingKey}";
    private static final String CONFIRM_PATH = "/v1/payments/confirm";
    private static final String CANCEL_PATH = "/v1/payments/{paymentKey}/cancel";
    private static final String LOOKUP_BY_ORDER_PATH = "/v1/payments/orders/{orderId}";

    /** 주문명은 제공자 화면과 카드 명세서에 찍힌다. 좌석·공연 정보를 넣지 않는다. */
    private static final String ORDER_NAME = "GETIT 티켓 거래";

    /** 조회한 결제가 이 상태면 승인된 적이 없다. 돈이 빠지지 않았으므로 실패로 확정해도 된다. */
    private static final Set<String> NEVER_APPROVED = Set.of("ABORTED", "EXPIRED");

    private static final ParameterizedTypeReference<Map<String, Object>> RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final RestClient restClient;
    private final Map<Merchant, String> authorizations;

    public TossCardPaymentGateway(TossPaymentsProperties properties, RestClient.Builder builder) {
        this.restClient = builder.baseUrl(properties.baseUrl()).build();
        this.authorizations = Map.of(
                Merchant.BILLING, basic(properties.secretKey()),
                Merchant.WIDGET, basic(properties.widgetSecretKey()));
    }

    /** 시크릿키 뒤에 콜론을 붙이고 Base64 — 비밀번호 없는 Basic 인증이다. */
    private static String basic(String secretKey) {
        return "Basic " + Base64.getEncoder().encodeToString(
                ((secretKey == null ? "" : secretKey) + ":").getBytes(StandardCharsets.UTF_8));
    }

    private String authorization(Merchant merchant) {
        return authorizations.get(merchant);
    }

    /** 자동구매. 저장된 빌링키로 임의 금액을 청구한다. */
    @Override
    public CardApproval approve(
            String providerIdempotencyKey, String providerOrderId, String billingKey,
            String customerKey, int amount) {

        return toApproval("빌링 승인", call("빌링 승인", () -> restClient.post()
                .uri(BILLING_APPROVE_PATH, billingKey)
                .header("Authorization", authorization(Merchant.BILLING))
                .header("Idempotency-Key", providerIdempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "customerKey", customerKey,
                        "amount", amount,
                        "orderId", providerOrderId,
                        "orderName", ORDER_NAME))
                .exchange((request, answer) -> classify(answer, TossDeclineCodes.APPROVAL))));
    }

    /**
     * 수동구매·가격제안. 프론트 위젯이 발급한 {@code paymentKey}로 확정한다.
     *
     * <p>{@code orderId}는 위젯이 쓴 값과 <b>같아야</b> 하며, 그래서 GETIT은 클라이언트
     * 멱등키를 그대로 {@code provider_order_id}로 쓴다(trade-api.md §4).
     */
    @Override
    public CardApproval confirm(
            String providerIdempotencyKey, String paymentKey, String providerOrderId, int amount) {

        return toApproval("결제 확정", call("결제 확정", () -> restClient.post()
                .uri(CONFIRM_PATH)
                .header("Authorization", authorization(Merchant.WIDGET))
                .header("Idempotency-Key", providerIdempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "paymentKey", paymentKey,
                        "orderId", providerOrderId,
                        "amount", amount))
                .exchange((request, answer) -> classify(answer, TossDeclineCodes.APPROVAL))));
    }

    /**
     * 환불. <b>항상 전액 취소</b>이므로 {@code cancelAmount}를 보내지 않는다.
     *
     * <p>카드 원문·CVC가 필요 없다 — {@code paymentKey} 하나로 끝난다({@code AP-PAY-011}).
     */
    @Override
    public CardCancellation cancel(
            String providerIdempotencyKey, String providerPaymentKey, Merchant merchant) {

        Answer response = call("결제 취소", () -> restClient.post()
                .uri(CANCEL_PATH, providerPaymentKey)
                .header("Authorization", authorization(merchant))
                .header("Idempotency-Key", providerIdempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("cancelReason", "GETIT 환불"))
                .exchange((request, answer) -> classify(answer, TossDeclineCodes.CANCEL)));

        if (response.outcome() != ProviderOutcome.SUCCEEDED) {
            return new CardCancellation(response.outcome(), null);
        }
        return new CardCancellation(ProviderOutcome.SUCCEEDED, transactionKeyOf(response.body()));
    }

    /**
     * 유실 복구의 <b>2차</b> 수단. 조회 전용이라 멱등키를 싣지 않는다.
     *
     * <p><b>결제가 있다는 사실만으로 성공으로 보지 않는다.</b> 승인에 실패했거나 인증만 하고 만료된
     * 결제도 조회에는 나온다. {@code CANCELED}는 승인됐다가 취소된 것이라 성공도 실패도 아니며 사람이
     * 확인한다.
     */
    @Override
    public CardApproval lookupByOrderId(String providerOrderId, Merchant merchant) {
        Answer response = call("주문 조회", () -> restClient.get()
                .uri(LOOKUP_BY_ORDER_PATH, providerOrderId)
                .header("Authorization", authorization(merchant))
                .exchange((request, answer) -> classify(answer, TossDeclineCodes.LOOKUP)));

        if (response.outcome() == ProviderOutcome.SUCCEEDED
                && NEVER_APPROVED.contains(String.valueOf(response.body().get("status")))) {
            return new CardApproval(ProviderOutcome.FAILED, null);
        }
        return toApproval("주문 조회", response);
    }

    // ---- 공통 -----------------------------------------------------------

    /**
     * §4.3의 분류표를 응답 하나에 적용한다.
     *
     * <p>4xx라도 {@code declines}에 있는 코드만 거절이다. 목록 밖은 전부 {@code UNKNOWN}이라 아래처럼
     * "판정이 아닌 4xx"가 실패로 확정되지 않는다 — 위젯 상점 키로 주문 조회를 부를 때 늘 오는
     * {@code 404 NOT_FOUND_MERCHANT}·{@code UNAUTHORIZED_KEY}(우리 설정 결함), 같은 키의 원 요청이 아직 도는
     * {@code ALREADY_PROCESSING_REQUEST}, {@code ALREADY_PROCESSED_PAYMENT}·{@code DUPLICATED_ORDER_ID}·
     * {@code ALREADY_CANCELED_PAYMENT}, 일시 장애인 {@code PROVIDER_ERROR}·{@code CARD_PROCESSING_ERROR},
     * 빈도 제한인 {@code FORBIDDEN_CONSECUTIVE_REQUEST}와 409·429(토스 오류 코드 문서, 2026-11-25 확인).
     *
     * @param declines 이 호출에서 "돈이 움직이지 않았다"고 믿어도 되는 코드. 없는 코드는 판별 불가다
     */
    private static Answer classify(
            RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response, Set<String> declines)
            throws java.io.IOException {

        HttpStatusCode status = response.getStatusCode();
        if (status.is2xxSuccessful()) {
            Map<String, Object> body = response.bodyTo(RESPONSE_TYPE);
            // 2xx인데 본문을 못 읽으면 결과를 모른다. 성공으로 치면 안 된다.
            return body == null || body.isEmpty()
                    ? Answer.UNKNOWN : new Answer(ProviderOutcome.SUCCEEDED, body);
        }
        // 오류 본문은 여기서만 읽는다. 2xx는 위에서 이미 돌아갔으므로 성공 경로를 건드리지 않는다.
        TossErrorReason reason = TossErrorReason.of(response);
        if (status.is4xxClientError() && reason.code() != null && declines.contains(reason.code())) {
            log.info("토스 카드 호출 거절. status={}, code={}, message={}",
                    status.value(), reason.code(), reason.message());
            return Answer.DECLINED;
        }
        log.warn("토스 카드 호출 판별 불가. status={}, code={}, message={}",
                status.value(), reason.code(), reason.message());
        return Answer.UNKNOWN;
    }

    private static CardApproval toApproval(String what, Answer response) {
        if (response.outcome() != ProviderOutcome.SUCCEEDED) {
            return new CardApproval(response.outcome(), null);
        }
        Object status = response.body().get("status");
        if (!"DONE".equals(status)) {
            log.warn("토스 {} 응답이 승인 완료가 아니다. 미확정으로 다룬다. status={}", what, status);
            return new CardApproval(ProviderOutcome.UNKNOWN, null);
        }
        Object paymentKey = response.body().get("paymentKey");
        if (paymentKey == null) {
            // 승인 응답에 취소 대상 식별자가 없다. 성공으로 확정하면 환불할 방법이 없어진다.
            log.warn("토스 {} 응답에 paymentKey가 없다. 미확정으로 다룬다.", what);
            return new CardApproval(ProviderOutcome.UNKNOWN, null);
        }
        return new CardApproval(ProviderOutcome.SUCCEEDED, String.valueOf(paymentKey));
    }

    private static Answer call(String what, Supplier<Answer> call) {
        try {
            return call.get();
        } catch (RuntimeException e) {
            // 연결 실패·타임아웃. 도달했는지 알 수 없으므로 UNKNOWN이다(§4.3).
            log.warn("토스 {} 호출 실패: {}", what, e.toString());
            return Answer.UNKNOWN;
        }
    }

    /** 응답 하나의 판정. 본문은 2xx일 때만 채워진다. */
    private record Answer(ProviderOutcome outcome, Map<String, Object> body) {

        private static final Answer DECLINED = new Answer(ProviderOutcome.FAILED, Map.of());
        private static final Answer UNKNOWN = new Answer(ProviderOutcome.UNKNOWN, Map.of());
    }

    /** 취소 응답은 {@code cancels[]} 배열이고 각 항목에 {@code transactionKey}가 있다. */
    @SuppressWarnings("unchecked")
    private static String transactionKeyOf(Map<String, Object> response) {
        Object cancels = response.get("cancels");
        if (cancels instanceof List<?> list && !list.isEmpty()
                && list.get(list.size() - 1) instanceof Map<?, ?> last) {
            Object key = ((Map<String, Object>) last).get("transactionKey");
            return key == null ? null : String.valueOf(key);
        }
        return null;
    }
}
