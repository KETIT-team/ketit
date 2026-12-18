package com.getit.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ProviderOutcome;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 토스 카드 게이트웨이의 <b>응답 분류</b>. 정본은 trade-api.md §4.3의 표다.
 *
 * <p>이 분류가 틀리면 돈이 사라진다 — 실제로는 성공한 건을 {@code FAILED}로 적으면 매물이
 * 즉시 풀려 다른 사람에게 팔리고, 구매자는 대금이 빠진 채 매물을 잃는다. 그래서 상태코드별
 * 판정을 전부 고정한다.
 *
 * <p>실제 토스를 부르지 않는다. {@link MockRestServiceServer}로 응답을 지어내 <b>우리 쪽
 * 판정</b>만 본다 — 제공자 동작이 아니라 계약 해석이 검증 대상이다.
 */
class TossCardPaymentGatewayTest {

    private static final String SECRET = "test_sk_dummy";
    private static final String WIDGET_SECRET = "test_gsk_dummy";
    private static final String BASE_URL = "https://api.tosspayments.test";

    private MockRestServiceServer server;
    private CardPaymentGateway gateway;
    private ch.qos.logback.classic.Logger gatewayLogger;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        gateway = new TossCardPaymentGateway(
                new TossPaymentsProperties(SECRET, WIDGET_SECRET, BASE_URL), builder);

        logs = new ListAppender<>();
        logs.start();
        gatewayLogger = (ch.qos.logback.classic.Logger)
                LoggerFactory.getLogger(TossCardPaymentGateway.class);
        gatewayLogger.setLevel(Level.INFO);
        gatewayLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        gatewayLogger.detachAppender(logs);
        gatewayLogger.setLevel(null);
    }

    private String loggedLines() {
        return logs.list.stream()
                .map(ILoggingEvent::getFormattedMessage)
                .reduce("", (a, b) -> a + b + "\n");
    }

    // ---- 분류표 -----------------------------------------------------------

    @Test
    @DisplayName("2xx는 SUCCEEDED이고 paymentKey를 그대로 싣는다")
    void success() {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"paymentKey":"pk-1","status":"DONE","totalAmount":10000}
                        """, MediaType.APPLICATION_JSON));

        CardPaymentGateway.CardApproval result =
                gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000);

        assertThat(result.outcome()).isEqualTo(ProviderOutcome.SUCCEEDED);
        assertThat(result.providerPaymentKey()).isEqualTo("pk-1");
    }

    @Test
    @DisplayName("문서에 적힌 거절 코드는 FAILED다")
    void clientErrorIsDecline() {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("""
                                {"code":"EXCEED_MAX_CARD_INSTALLMENT_PLAN","message":"한도 초과"}
                                """)
                        .contentType(MediaType.APPLICATION_JSON));

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.FAILED);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "ALREADY_PROCESSING_REQUEST", "ALREADY_PROCESSED_PAYMENT", "DUPLICATED_ORDER_ID",
            "PROVIDER_ERROR", "CARD_PROCESSING_ERROR", "FORBIDDEN_CONSECUTIVE_REQUEST"})
    @DisplayName("4xx라도 진행 중·이미 처리·일시 장애 코드는 UNKNOWN이다 — 거절 판정이 아니다")
    void undecidedClientErrorIsUnknown(String code) {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("{\"code\":\"" + code + "\",\"message\":\"x\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.ValueSource(ints = {409, 429})
    @DisplayName("409·429는 UNKNOWN이다 — 충돌과 빈도 제한은 거절이 아니다")
    void conflictAndThrottleAreUnknown(int status) {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withStatus(HttpStatus.valueOf(status))
                        .body("{\"code\":\"SOMETHING\",\"message\":\"x\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
    }

    @Test
    @DisplayName("5xx는 FAILED가 아니라 UNKNOWN이다")
    void serverErrorIsUnknown() {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1")).andRespond(withServerError());

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
    }

    @Test
    @DisplayName("2xx인데 본문을 못 읽으면 성공으로 치지 않는다")
    void unreadableBodyIsUnknown() {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
    }

    @Test
    @DisplayName("2xx인데 paymentKey가 없으면 UNKNOWN이다 — 취소할 대상이 없다")
    void missingPaymentKeyIsUnknown() {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withSuccess("{\"status\":\"DONE\"}", MediaType.APPLICATION_JSON));

        CardPaymentGateway.CardApproval result =
                gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000);

        // 성공으로 확정하면 환불할 방법이 없어진다.
        assertThat(result.outcome()).isEqualTo(ProviderOutcome.UNKNOWN);
        assertThat(result.providerPaymentKey()).isNull();
    }

    // ---- 요청 모양 --------------------------------------------------------

    @Test
    @DisplayName("승인은 Basic 인증과 호출자가 준 멱등키를 그대로 싣는다")
    void approveRequestShape() {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", basicOf(SECRET)))
                // 이 키를 여기서 새로 만들면 재시도가 두 번째 청구가 된다.
                .andExpect(header("Idempotency-Key", "idem-1"))
                .andExpect(jsonPath("$.customerKey").value("getit-user-7"))
                .andExpect(jsonPath("$.orderId").value("order-1"))
                .andExpect(jsonPath("$.amount").value(10_000))
                .andExpect(jsonPath("$.orderName").exists())
                .andRespond(withSuccess("{\"paymentKey\":\"pk-1\",\"status\":\"DONE\"}", MediaType.APPLICATION_JSON));

        gateway.approve("idem-1", "order-1", "bk-1", "getit-user-7", 10_000);
        server.verify();
    }

    @Test
    @DisplayName("확정은 위젯이 준 paymentKey와 같은 orderId를 보낸다")
    void confirmRequestShape() {
        server.expect(requestTo(BASE_URL + "/v1/payments/confirm"))
                .andExpect(method(HttpMethod.POST))
                // 위젯 상점 키다. 빌링 키로 부르면 토스가 "주문서형 연동 키를 쓰라"며 거절한다.
                .andExpect(header("Authorization", basicOf(WIDGET_SECRET)))
                .andExpect(jsonPath("$.paymentKey").value("pk-widget"))
                .andExpect(jsonPath("$.orderId").value("order-1"))
                .andExpect(jsonPath("$.amount").value(5_000))
                .andRespond(withSuccess("{\"paymentKey\":\"pk-widget\",\"status\":\"DONE\"}", MediaType.APPLICATION_JSON));

        assertThat(gateway.confirm("idem-1", "pk-widget", "order-1", 5_000).outcome())
                .isEqualTo(ProviderOutcome.SUCCEEDED);
        server.verify();
    }

    @Test
    @DisplayName("취소는 전액이므로 cancelAmount를 보내지 않는다")
    void cancelIsAlwaysFullAmount() {
        server.expect(requestTo(BASE_URL + "/v1/payments/pk-1/cancel"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.cancelReason").exists())
                .andExpect(jsonPath("$.cancelAmount").doesNotExist())
                .andRespond(withSuccess("""
                        {"status":"CANCELED","cancels":[{"transactionKey":"ck-1","cancelAmount":10000}]}
                        """, MediaType.APPLICATION_JSON));

        CardPaymentGateway.CardCancellation result = gateway.cancel("idem-1", "pk-1", CardPaymentGateway.Merchant.BILLING);

        assertThat(result.outcome()).isEqualTo(ProviderOutcome.SUCCEEDED);
        assertThat(result.providerCancelKey()).isEqualTo("ck-1");
        server.verify();
    }

    @Test
    @DisplayName("조회는 GET이고 멱등키를 싣지 않는다 — 상태를 바꾸지 않는 호출이다")
    void lookupIsReadOnly() {
        server.expect(requestTo(BASE_URL + "/v1/payments/orders/order-1"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(content().string(""))
                .andRespond(withSuccess("{\"paymentKey\":\"pk-1\",\"status\":\"DONE\"}", MediaType.APPLICATION_JSON));

        assertThat(gateway.lookupByOrderId("order-1", CardPaymentGateway.Merchant.BILLING).outcome())
                .isEqualTo(ProviderOutcome.SUCCEEDED);
        server.verify();
    }

    // ---- 거절 사유 로깅 ----------------------------------------------------
    // 개발 서버에서 카드 결제가 한 번도 성공하지 못했는데 로그에 status=400만 남아 원인을
    // 좁힐 수 없었다. 토스가 준 code·message까지 남긴다. 본문 통째로는 안 된다 — 이 경로의
    // 요청 본문에 카드번호·카드비밀번호·생년월일이 실린다(AP-NOTIFY-003).

    @Test
    @DisplayName("4xx 거절은 토스가 준 code와 message를 함께 남긴다")
    void declineLogsProviderReason() {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("""
                                {"code":"REJECT_CARD_COMPANY","message":"카드사에서 거절되었습니다"}
                                """)
                        .contentType(MediaType.APPLICATION_JSON));

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.FAILED);
        assertThat(loggedLines())
                .contains("status=400")
                .contains("REJECT_CARD_COMPANY")
                .contains("카드사에서 거절되었습니다");
    }

    @Test
    @DisplayName("5xx 판별 불가도 사유를 남긴다 — 여기가 사유가 가장 아쉬운 자리다")
    void unknownLogsProviderReason() {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY)
                        .body("{\"code\":\"FAILED_INTERNAL_SYSTEM_PROCESSING\",\"message\":\"내부 오류\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
        assertThat(loggedLines())
                .contains("status=502")
                .contains("FAILED_INTERNAL_SYSTEM_PROCESSING")
                .contains("내부 오류");
    }

    @Test
    @DisplayName("본문이 비었거나 JSON이 아니어도 터지지 않고 상태코드는 남는다")
    void unparsableErrorBodyStillLogsStatus() {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).body(""));

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
        assertThat(loggedLines()).contains("status=400").contains("code=null");

        logs.list.clear();
        server.reset();
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .body("<html>gateway timeout</html>")
                        .contentType(MediaType.TEXT_HTML));

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
        assertThat(loggedLines()).contains("status=400").contains("code=null");
    }

    @Test
    @DisplayName("추출기는 본문이 없거나 배열이어도 null로 물러난다")
    void reasonParsingDegrades() {
        assertThat(TossErrorReason.parse(new byte[0])).isEqualTo(new TossErrorReason(null, null));
        assertThat(TossErrorReason.parse("[1,2]".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(new TossErrorReason(null, null));
        assertThat(TossErrorReason.parse("{\"message\":\"사유만 있다\"}".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(new TossErrorReason(null, "사유만 있다"));
    }

    // ---- 상점 선택 (S15P21B105-111) ---------------------------------------
    // 토스는 연동 방식별로 상점이 갈리고 한 키로 두 경로를 다 쓸 수 없다. 취소·조회는
    // 원 결제를 만든 상점으로 가야 하며, 틀리면 "그런 결제 없음"이 돌아온다.

    @Test
    @DisplayName("취소는 원 결제를 만든 상점의 키로 간다")
    void cancelUsesOriginatingMerchantKey() {
        server.expect(requestTo(BASE_URL + "/v1/payments/pk-1/cancel"))
                .andExpect(header("Authorization", basicOf(WIDGET_SECRET)))
                .andRespond(withSuccess("{\"status\":\"CANCELED\",\"cancels\":[{\"transactionKey\":\"ck-1\"}]}",
                        MediaType.APPLICATION_JSON));

        assertThat(gateway.cancel("idem-1", "pk-1", CardPaymentGateway.Merchant.WIDGET).outcome())
                .isEqualTo(ProviderOutcome.SUCCEEDED);
        server.verify();
    }

    @Test
    @DisplayName("조회도 원 결제를 만든 상점의 키로 간다")
    void lookupUsesOriginatingMerchantKey() {
        server.expect(requestTo(BASE_URL + "/v1/payments/orders/order-1"))
                .andExpect(header("Authorization", basicOf(WIDGET_SECRET)))
                .andRespond(withSuccess("{\"paymentKey\":\"pk-1\",\"status\":\"DONE\"}", MediaType.APPLICATION_JSON));

        assertThat(gateway.lookupByOrderId("order-1", CardPaymentGateway.Merchant.WIDGET).outcome())
                .isEqualTo(ProviderOutcome.SUCCEEDED);
        server.verify();
    }

    @Test
    @DisplayName("상점·키 설정 오류는 거절이 아니라 UNKNOWN이다 — FAILED로 적으면 매물이 풀린다")
    void merchantMisconfigurationIsUnknownNotFailed() {
        // 위젯 상점(문서 상점 테스트 키)은 주문 조회를 지원하지 않아 언제나 이 응답을 준다.
        // FAILED로 읽으면 실제로 승인된 결제가 "승인된 적 없음"으로 확정된다.
        server.expect(requestTo(BASE_URL + "/v1/payments/orders/order-1"))
                .andRespond(withStatus(HttpStatus.NOT_FOUND)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"NOT_FOUND_MERCHANT\",\"message\":\"존재하지 않는 상점 정보 입니다.\"}"));

        assertThat(gateway.lookupByOrderId("order-1", CardPaymentGateway.Merchant.WIDGET).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
    }

    @Test
    @DisplayName("결제수단이 상점을 정한다 — agent_id가 아니다")
    void merchantComesFromPaymentMethodNotAgent() {
        // 등록 카드를 지목한 수동구매는 agent_id가 없는데도 빌링키로 승인한다(S15P21B105-122).
        // agent_id로 가르면 그 결제의 환불이 위젯 상점을 찾아가 실패한다.
        assertThat(CardPaymentGateway.Merchant.of(5L)).isEqualTo(CardPaymentGateway.Merchant.BILLING);
        assertThat(CardPaymentGateway.Merchant.of(null)).isEqualTo(CardPaymentGateway.Merchant.WIDGET);
    }

    // ---- 거절과 판별 불가 -------------------------------------------------
    // 4xx라고 전부 거절이 아니다. "이미 승인된 결제"·"같은 요청이 아직 처리 중"도 4xx로 온다.
    // 그걸 FAILED로 적으면 돈이 빠진 결제의 매물이 다시 팔린다(trade-api.md §4.3).

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
            "400, ALREADY_PROCESSED_PAYMENT",
            "400, ALREADY_PROCESSING_REQUEST",
            "400, DUPLICATED_ORDER_ID",
            "400, PROVIDER_ERROR",
            "400, CARD_PROCESSING_ERROR",
            "400, INVALID_REQUEST",
            "401, UNAUTHORIZED_KEY",
            "403, FORBIDDEN_REQUEST",
            "404, NOT_FOUND_MERCHANT",
            "409, IDEMPOTENT_REQUEST_PROCESSING",
            "429, TOO_MANY_REQUESTS",
            "400, SOME_CODE_ADDED_LATER"})
    @DisplayName("거절 목록에 없는 4xx는 승인·확정 모두 UNKNOWN이다")
    void undocumentedClientErrorIsUnknown(int status, String code) {
        errorFrom("/v1/billing/bk-1", status, code);
        errorFrom("/v1/payments/confirm", status, code);

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
        assertThat(gateway.confirm("idem-1", "pk-1", "order-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
    }

    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
            "403, REJECT_CARD_PAYMENT",
            "403, REJECT_CARD_COMPANY",
            "400, INVALID_STOPPED_CARD",
            "400, EXCEED_MAX_DAILY_PAYMENT_COUNT",
            "403, EXCEED_MAX_ONE_DAY_AMOUNT"})
    @DisplayName("카드사 거절·한도 초과는 승인·확정 모두 FAILED다")
    void documentedDeclineIsFailed(int status, String code) {
        errorFrom("/v1/billing/bk-1", status, code);
        errorFrom("/v1/payments/confirm", status, code);

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.FAILED);
        assertThat(gateway.confirm("idem-1", "pk-1", "order-1", 10_000).outcome())
                .isEqualTo(ProviderOutcome.FAILED);
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
            "403, NOT_CANCELABLE_PAYMENT, FAILED",
            "403, EXCEED_MAX_REFUND_DUE, FAILED",
            // 이미 취소됐다 = 돈이 벌써 돌아갔다. 실패로 적으면 환불된 거래를 안 된 것으로 안다.
            "400, ALREADY_CANCELED_PAYMENT, UNKNOWN",
            "400, ALREADY_REFUND_PAYMENT, UNKNOWN",
            "409, IDEMPOTENT_REQUEST_PROCESSING, UNKNOWN",
            // 승인 거절 코드는 취소의 거절이 아니다.
            "403, REJECT_CARD_PAYMENT, UNKNOWN"})
    @DisplayName("취소는 취소용 거절 코드만 FAILED다")
    void cancelRefusals(int status, String code, ProviderOutcome expected) {
        errorFrom("/v1/payments/pk-1/cancel", status, code);

        assertThat(gateway.cancel("idem-1", "pk-1", CardPaymentGateway.Merchant.BILLING).outcome())
                .isEqualTo(expected);
    }

    @ParameterizedTest(name = "승인 응답 {0}")
    @ValueSource(strings = {"READY", "IN_PROGRESS", "WAITING_FOR_DEPOSIT", "CANCELED", "ABORTED", "EXPIRED"})
    @DisplayName("2xx라도 status가 DONE이 아니면 승인 성공으로 치지 않는다")
    void approvalRequiresDone(String paymentStatus) {
        server.expect(requestTo(BASE_URL + "/v1/billing/bk-1"))
                .andRespond(withSuccess(
                        "{\"paymentKey\":\"pk-1\",\"status\":\"" + paymentStatus + "\"}",
                        MediaType.APPLICATION_JSON));

        assertThat(gateway.approve("idem-1", "order-1", "bk-1", "getit-user-1", 10_000).outcome())
                .isNotEqualTo(ProviderOutcome.SUCCEEDED);
    }

    @ParameterizedTest(name = "조회 {0} → {1}")
    @CsvSource({
            "DONE, SUCCEEDED",
            "ABORTED, FAILED",
            "EXPIRED, FAILED",
            "IN_PROGRESS, UNKNOWN",
            "READY, UNKNOWN",
            "CANCELED, UNKNOWN",
            "PARTIAL_CANCELED, UNKNOWN"})
    @DisplayName("주문 조회는 결제가 있다는 사실이 아니라 그 상태를 본다")
    void lookupReadsPaymentStatus(String paymentStatus, ProviderOutcome expected) {
        server.expect(requestTo(BASE_URL + "/v1/payments/orders/order-1"))
                .andRespond(withSuccess(
                        "{\"paymentKey\":\"pk-1\",\"status\":\"" + paymentStatus + "\"}",
                        MediaType.APPLICATION_JSON));

        assertThat(gateway.lookupByOrderId("order-1", CardPaymentGateway.Merchant.BILLING).outcome())
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("조회에서 그런 결제가 없다고 하면 승인된 적이 없는 것이다 — FAILED")
    void lookupNotFoundPaymentIsFailed() {
        errorFrom("/v1/payments/orders/order-1", 404, "NOT_FOUND_PAYMENT");

        assertThat(gateway.lookupByOrderId("order-1", CardPaymentGateway.Merchant.BILLING).outcome())
                .isEqualTo(ProviderOutcome.FAILED);
    }

    private void errorFrom(String path, int status, String code) {
        server.expect(requestTo(BASE_URL + path))
                .andRespond(withStatus(HttpStatus.valueOf(status))
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":\"" + code + "\",\"message\":\"사유\"}"));
    }

    private static String basicOf(String secret) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((secret + ":").getBytes(StandardCharsets.UTF_8));
    }
}
