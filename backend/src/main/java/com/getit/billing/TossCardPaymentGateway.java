package com.getit.billing;

import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ProviderOutcome;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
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
 * <p>{@link TossBillingKeyGateway}와 같은 패턴이다 — 같은 Basic 인증, 같은 {@code baseUrl},
 * 같은 상태코드 분류. 빌링키 발급·삭제는 그쪽, 돈이 움직이는 네 호출은 여기다.
 *
 * <h2>분류는 구현 재량이 아니다</h2>
 * §4.3의 표를 그대로 옮긴다.
 * <ul>
 *   <li><b>2xx</b> → {@link ProviderOutcome#SUCCEEDED}</li>
 *   <li><b>4xx</b> → {@link ProviderOutcome#FAILED}. 문서화된 업무 거절이다</li>
 *   <li><b>그 밖 전부</b>(5xx·타임아웃·연결 실패·본문 파싱 실패) →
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

        return toApproval("빌링 승인", () -> restClient.post()
                .uri(BILLING_APPROVE_PATH, billingKey)
                .header("Authorization", authorization(Merchant.BILLING))
                .header("Idempotency-Key", providerIdempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "customerKey", customerKey,
                        "amount", amount,
                        "orderId", providerOrderId,
                        "orderName", ORDER_NAME))
                .exchange(this::classify));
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

        return toApproval("결제 확정", () -> restClient.post()
                .uri(CONFIRM_PATH)
                .header("Authorization", authorization(Merchant.WIDGET))
                .header("Idempotency-Key", providerIdempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "paymentKey", paymentKey,
                        "orderId", providerOrderId,
                        "amount", amount))
                .exchange(this::classify));
    }

    /**
     * 환불. <b>항상 전액 취소</b>이므로 {@code cancelAmount}를 보내지 않는다.
     *
     * <p>카드 원문·CVC가 필요 없다 — {@code paymentKey} 하나로 끝난다({@code AP-PAY-011}).
     */
    @Override
    public CardCancellation cancel(
            String providerIdempotencyKey, String providerPaymentKey, Merchant merchant) {

        Map<String, Object> response = call("결제 취소", () -> restClient.post()
                .uri(CANCEL_PATH, providerPaymentKey)
                .header("Authorization", authorization(merchant))
                .header("Idempotency-Key", providerIdempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("cancelReason", "GETIT 환불"))
                .exchange(this::classify));

        if (response == null) {
            return new CardCancellation(ProviderOutcome.FAILED, null);
        }
        if (response.isEmpty()) {
            return new CardCancellation(ProviderOutcome.UNKNOWN, null);
        }
        return new CardCancellation(ProviderOutcome.SUCCEEDED, transactionKeyOf(response));
    }

    /**
     * 유실 복구의 <b>2차</b> 수단. 조회 전용이라 멱등키를 싣지 않는다.
     *
     * <p>없는 주문은 404 → {@code FAILED}가 아니라 <b>승인된 적이 없다</b>는 뜻이므로 그대로
     * {@code FAILED}로 본다. 승인이 실제로 있었다면 토스가 그 주문을 갖고 있다.
     */
    @Override
    public CardApproval lookupByOrderId(String providerOrderId, Merchant merchant) {
        return toApproval("주문 조회", () -> restClient.get()
                .uri(LOOKUP_BY_ORDER_PATH, providerOrderId)
                .header("Authorization", authorization(merchant))
                .exchange(this::classify));
    }

    // ---- 공통 -----------------------------------------------------------

    /**
     * §4.3의 분류표를 상태코드에 적용한다.
     *
     * @return 2xx면 본문, 4xx면 {@code null}(명확한 거절). 그 밖에는 예외를 던져 UNKNOWN으로 간다
     */
    private Map<String, Object> classify(
            org.springframework.http.HttpRequest request,
            RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response)
            throws java.io.IOException {

        HttpStatusCode status = response.getStatusCode();
        if (status.is2xxSuccessful()) {
            Map<String, Object> body = response.bodyTo(RESPONSE_TYPE);
            // 2xx인데 본문을 못 읽으면 결과를 모른다. 성공으로 치면 안 된다.
            return body == null ? Map.of() : body;
        }
        // 오류 본문은 여기서만 읽는다. 2xx는 위에서 이미 돌아갔으므로 성공 경로를 건드리지 않는다.
        TossErrorReason reason = TossErrorReason.of(response);
        if (status.is4xxClientError() && !isMisconfiguration(reason) && !isUndecided(status, reason)) {
            log.info("토스 카드 호출 거절. status={}, code={}, message={}",
                    status.value(), reason.code(), reason.message());
            return null;
        }
        log.warn("토스 카드 호출 판별 불가. status={}, code={}, message={}",
                status.value(), reason.code(), reason.message());
        throw new ProviderUnknownException();
    }

    /**
     * 우리 쪽 설정 결함을 업무 거절과 갈라낸다.
     *
     * <p>4xx는 원칙적으로 {@code FAILED}지만 이 둘은 <b>제공자가 우리 요청을 판정한 결과가
     * 아니다.</b> 상점·키를 잘못 골랐다는 뜻이므로 결제의 성패에 대해 아무것도 말해 주지
     * 않는다. {@code FAILED}로 적으면 실제로 승인된 건이 실패로 확정돼 매물이 풀린다 —
     * 되돌릴 수 없는 쪽이다.
     *
     * <p>실측으로 걸린 경로다. 위젯 상점(문서 상점 테스트 키)은
     * {@code GET /v1/payments/orders/}를 아예 지원하지 않아 언제나
     * {@code 404 NOT_FOUND_MERCHANT}를 준다. 그대로 두면 대사 2차 수단이 위젯 결제를 전부
     * "승인된 적 없음"으로 확정한다.
     */
    private static boolean isMisconfiguration(TossErrorReason reason) {
        return "NOT_FOUND_MERCHANT".equals(reason.code()) || "UNAUTHORIZED_KEY".equals(reason.code());
    }

    /**
     * 4xx지만 <b>결제가 거절됐다는 뜻이 아닌</b> 응답. 토스 오류 코드 문서(2026-11-25 확인)에서 골랐다.
     *
     * <ul>
     *   <li>{@code ALREADY_PROCESSING_REQUEST}(400 "이미 처리중인 요청입니다") — 같은 키의 원 요청이
     *       아직 도는 중이다. 토스가 느린 구간에 대사가 같은 키로 재전송하면 이 응답을 받는다.
     *       {@code FAILED}로 적으면 매물이 풀린 뒤 원 승인이 끝나 돈만 빠져나간다.</li>
     *   <li>{@code ALREADY_PROCESSED_PAYMENT}(400 "이미 처리된 결제 입니다") — 이미 승인됐다는 뜻에 가깝다.</li>
     *   <li>{@code DUPLICATED_ORDER_ID}(400) — 그 주문번호로 이미 승인·취소가 진행됐다.</li>
     *   <li>{@code PROVIDER_ERROR}(400 "일시적인 오류")·{@code CARD_PROCESSING_ERROR}(400 "카드사에서 오류") —
     *       판정이 아니라 일시 장애다.</li>
     *   <li>{@code FORBIDDEN_CONSECUTIVE_REQUEST}(403 "반복적인 요청은 허용되지 않습니다") — 요청 빈도 제한.</li>
     *   <li>{@code ALREADY_CANCELED_PAYMENT}(400) — 환불이 이미 됐다는 뜻이다. {@code FAILED}로 적으면
     *       환불이 종결 상태로 묻힌다.</li>
     *   <li>상태코드 409·429 — 충돌·빈도 제한. 문서에 없지만 게이트웨이 앞단이 낼 수 있다.</li>
     * </ul>
     *
     * <p>§4.3 원칙(모르는 것은 {@code UNKNOWN})을 따른다. {@code UNKNOWN}이면 같은 멱등키 재전송과
     * 주문 조회가 정확히 확정한다. 남은 4xx는 여전히 {@code FAILED}다 — §4.3이 요구하는 "문서화된 거절
     * 코드만 FAILED" 허용 목록 방식으로 좁히는 일은 아직 남아 있다.
     */
    private static final java.util.Set<String> UNDECIDED_CODES = java.util.Set.of(
            "ALREADY_PROCESSING_REQUEST",
            "ALREADY_PROCESSED_PAYMENT",
            "DUPLICATED_ORDER_ID",
            "PROVIDER_ERROR",
            "CARD_PROCESSING_ERROR",
            "FORBIDDEN_CONSECUTIVE_REQUEST",
            "ALREADY_CANCELED_PAYMENT");

    private static boolean isUndecided(HttpStatusCode status, TossErrorReason reason) {
        // Set.of는 contains(null)에서 NPE를 던진다. 본문이 비면 code가 null이다.
        return status.value() == 409 || status.value() == 429
                || (reason.code() != null && UNDECIDED_CODES.contains(reason.code()));
    }

    private CardApproval toApproval(String what, java.util.function.Supplier<Map<String, Object>> call) {
        Map<String, Object> response = call(what, call);
        if (response == null) {
            return new CardApproval(ProviderOutcome.FAILED, null);
        }
        if (response.isEmpty()) {
            return new CardApproval(ProviderOutcome.UNKNOWN, null);
        }
        Object paymentKey = response.get("paymentKey");
        if (paymentKey == null) {
            // 승인 응답에 취소 대상 식별자가 없다. 성공으로 확정하면 환불할 방법이 없어진다.
            log.warn("토스 {} 응답에 paymentKey가 없다. 미확정으로 다룬다.", what);
            return new CardApproval(ProviderOutcome.UNKNOWN, null);
        }
        return new CardApproval(ProviderOutcome.SUCCEEDED, String.valueOf(paymentKey));
    }

    /**
     * @return 2xx 본문, 명확한 거절이면 {@code null}, 판별 불가면 빈 맵
     */
    private Map<String, Object> call(String what, java.util.function.Supplier<Map<String, Object>> call) {
        try {
            return call.get();
        } catch (ProviderUnknownException e) {
            return Map.of();
        } catch (RuntimeException e) {
            // 연결 실패·타임아웃. 도달했는지 알 수 없으므로 UNKNOWN이다(§4.3).
            log.warn("토스 {} 호출 실패: {}", what, e.toString());
            return Map.of();
        }
    }

    /**
     * 5xx를 UNKNOWN으로 옮기기 위한 내부 신호. 밖으로 나가지 않는다.
     *
     * <p>{@link TossBillingKeyGateway}에도 같은 것이 있지만 그쪽은 {@code private}이다.
     * 공용으로 빼면 두 게이트웨이가 한 파일을 공유하게 되는데, 지금은 각자 독립적으로
     * 손대는 편이 낫다 — 다섯 줄짜리 신호 클래스라 중복 비용이 거의 없다.
     */
    private static final class ProviderUnknownException extends RuntimeException {

        private ProviderUnknownException() {
            super(null, null, false, false);
        }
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
