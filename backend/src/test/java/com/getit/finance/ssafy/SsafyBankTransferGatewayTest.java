package com.getit.finance.ssafy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.getit.contract.BankTransferGateway;
import com.getit.contract.BankTransferGateway.TransferResult;
import com.getit.contract.ProviderOutcome;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 정산 이체 게이트웨이의 판정과 대사 조회.
 *
 * <p>여기서 틀리면 돈이 두 번 나간다 — 실제로 실행된 이체를 {@code FAILED}로 적으면
 * 호출자가 재이체를 예약한다. 그래서 5xx·타임아웃은 {@code UNKNOWN}으로 고정한다.
 */
class SsafyBankTransferGatewayTest {

    private static final String BASE_URL = "https://finopenapi.ssafy.test";
    private static final String API_KEY = "apikey00000000000000000000000000";
    private static final String PLATFORM_USER_KEY = "platform-user-key";
    private static final String PLATFORM_ACCOUNT = "0019999999999";
    private static final String SELLER_ACCOUNT = "0011234567890";
    private static final String TRANSFER_URL =
            BASE_URL + "/edu/demandDeposit/updateDemandDepositAccountTransfer";
    private static final String HISTORY_URL =
            BASE_URL + "/edu/demandDeposit/inquireTransactionHistoryList";

    private MockRestServiceServer server;
    private BankTransferGateway gateway;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        gateway = new SsafyBankTransferGateway(
                new SsafyFinanceClient(builder.build(), API_KEY),
                PLATFORM_USER_KEY, PLATFORM_ACCOUNT);
    }

    // ---- 이체 -----------------------------------------------------------

    @Test
    @DisplayName("출금은 플랫폼 계좌, 입금은 판매자 계좌이고 요약에 대사 표식을 싣는다")
    void transferUsesPlatformAccountAsWithdrawal() {
        server.expect(requestTo(TRANSFER_URL))
                .andExpect(jsonPath("$.withdrawalAccountNo").value(PLATFORM_ACCOUNT))
                .andExpect(jsonPath("$.depositAccountNo").value(SELLER_ACCOUNT))
                // 숫자가 아니라 문자열이어야 한다. 숫자로 보내면 제공자가 Q1001로 거절한다.
                .andExpect(jsonPath("$.transactionBalance").value("48000"))
                .andExpect(jsonPath("$.withdrawalTransactionSummary").value("SETL-77"))
                .andExpect(jsonPath("$.Header.userKey").value(PLATFORM_USER_KEY))
                .andExpect(jsonPath("$.Header.institutionTransactionUniqueNo").value("tx-1"))
                .andRespond(withSuccess("""
                        {"Header":{"responseCode":"H0000"},
                         "REC":[{"transactionUniqueNo":501,"transactionType":"1",
                                 "accountNo":"0011234567890"},
                                {"transactionUniqueNo":502,"transactionType":"2",
                                 "accountNo":"0019999999999"}]}
                        """, MediaType.APPLICATION_JSON));

        TransferResult result =
                gateway.transfer("tx-1", "001", SELLER_ACCOUNT, 48_000, "SETL-77");

        assertThat(result.outcome()).isEqualTo(ProviderOutcome.SUCCEEDED);
        // 대사 때 조회하는 것이 플랫폼 계좌 내역이므로 출금 레그(transactionType=2)를 저장한다.
        assertThat(result.providerTransactionId()).isEqualTo("502");
        server.verify();
    }

    @Test
    @DisplayName("200이어도 결과 코드가 없으면 UNKNOWN이다 — 보냈는지 모르는 돈을 보냈다고 적지 않는다")
    void successWithoutResponseCodeIsUnknown() {
        server.expect(requestTo(TRANSFER_URL)).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        TransferResult result = gateway.transfer("tx-2", "001", SELLER_ACCOUNT, 48_000, "SETL-78");

        assertThat(result.outcome()).isEqualTo(ProviderOutcome.UNKNOWN);
    }

    @Test
    @DisplayName("5xx는 UNKNOWN이다 — 재이체 금지이고 실패 코드도 없다")
    void serverErrorIsUnknown() {
        server.expect(requestTo(TRANSFER_URL)).andRespond(withServerError());

        TransferResult result = gateway.transfer("tx-2", "001", SELLER_ACCOUNT, 48_000, "SETL-78");

        assertThat(result.outcome()).isEqualTo(ProviderOutcome.UNKNOWN);
        assertThat(result.failureCode()).isNull();
        assertThat(result.providerTransactionId()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Q1000", "H1007", "Z9999"})
    @DisplayName("실행 전 거절이라고 믿을 수 없는 코드는 실패가 아니라 UNKNOWN이다 — 실패로 적으면 재이체가 열린다")
    void untrustedRejectionIsUnknown(String code) {
        server.expect(requestTo(TRANSFER_URL))
                .andRespond(withBadRequest()
                        .body("{\"Header\":{\"responseCode\":\"" + code + "\"}}")
                        .contentType(MediaType.APPLICATION_JSON));

        TransferResult result = gateway.transfer("tx-5", "001", SELLER_ACCOUNT, 48_000, "SETL-81");

        assertThat(result.outcome()).isEqualTo(ProviderOutcome.UNKNOWN);
        assertThat(result.failureCode()).isNull();
    }

    @Test
    @DisplayName("잔액 부족(A1014)은 실행 전 거절이라 실패이고 코드를 남긴다")
    void insufficientBalanceIsRetryable() {
        server.expect(requestTo(TRANSFER_URL))
                .andRespond(withBadRequest()
                        .body("{\"Header\":{\"responseCode\":\"A1014\"}}")
                        .contentType(MediaType.APPLICATION_JSON));

        TransferResult result = gateway.transfer("tx-3", "001", SELLER_ACCOUNT, 48_000, "SETL-79");

        assertThat(result.outcome()).isEqualTo(ProviderOutcome.FAILED);
        assertThat(result.failureCode()).isEqualTo("A1014");
    }

    @Test
    @DisplayName("계좌번호 오류(A1003)도 실행 전 거절이다 — 판매자가 고칠 실패라 코드로 구분한다")
    void accountErrorIsNotRetryable() {
        server.expect(requestTo(TRANSFER_URL))
                .andRespond(withBadRequest()
                        .body("{\"Header\":{\"responseCode\":\"A1003\"}}")
                        .contentType(MediaType.APPLICATION_JSON));

        TransferResult result = gateway.transfer("tx-4", "001", "0000000000000", 48_000, "SETL-80");

        assertThat(result.outcome()).isEqualTo(ProviderOutcome.FAILED);
        assertThat(result.failureCode()).isEqualTo("A1003");
    }

    // ---- 대사 조회 -------------------------------------------------------

    @Test
    @DisplayName("요약 표식과 상대 계좌가 함께 맞는 거래만 원거래로 인정한다")
    void lookupMatchesSummaryAndCounterpart() {
        server.expect(requestTo(HISTORY_URL))
                .andExpect(jsonPath("$.accountNo").value(PLATFORM_ACCOUNT))
                .andExpect(jsonPath("$.transactionType").value("D"))
                .andRespond(withSuccess("""
                        {"Header":{"responseCode":"H0000"},
                         "REC":{"totalCount":"2","list":[
                           {"transactionUniqueNo":601,"transactionSummary":"SETL-77",
                            "transactionAccountNo":"0018888888888"},
                           {"transactionUniqueNo":602,"transactionSummary":"SETL-77",
                            "transactionAccountNo":"0011234567890"}]}}
                        """, MediaType.APPLICATION_JSON));

        TransferResult result = gateway.lookupHistory("001", SELLER_ACCOUNT, "SETL-77");

        assertThat(result.outcome()).isEqualTo(ProviderOutcome.SUCCEEDED);
        assertThat(result.providerTransactionId()).isEqualTo("602");
    }

    @Test
    @DisplayName("조회한 기간에 원거래가 없어도 이체 실패로 단정하지 않는다 — UNKNOWN")
    void lookupNotFoundIsUnknown() {
        server.expect(requestTo(HISTORY_URL))
                .andRespond(withSuccess("""
                        {"Header":{"responseCode":"H0000"},"REC":{"totalCount":"0","list":[]}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(gateway.lookupHistory("001", SELLER_ACCOUNT, "SETL-77").outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
    }

    @Test
    @DisplayName("조회 자체가 실패하면 판별 불가다 — 호출자가 REVIEW_REQUIRED로 올린다")
    void lookupFailureIsUnknown() {
        server.expect(requestTo(HISTORY_URL)).andRespond(withServerError());

        assertThat(gateway.lookupHistory("001", SELLER_ACCOUNT, "SETL-77").outcome())
                .isEqualTo(ProviderOutcome.UNKNOWN);
    }

    // ---- 기관거래고유번호 채번 --------------------------------------------

    @Test
    @DisplayName("마커 없는 조회는 요청마다 새 기관거래고유번호를 채번한다(중복은 H1007)")
    void generatesNewInstitutionTxIdPerRequest() {
        Set<String> seen = new HashSet<>();
        server.expect(ExpectedCount.times(3), requestTo(HISTORY_URL))
                .andExpect(request -> seen.add(institutionTxIdOf(request.getBody().toString())))
                .andRespond(withSuccess("""
                        {"Header":{"responseCode":"H0000"},"REC":{"list":[]}}
                        """, MediaType.APPLICATION_JSON));

        for (int i = 0; i < 3; i++) {
            gateway.lookupHistory("001", SELLER_ACCOUNT, "SETL-77");
        }

        assertThat(seen).hasSize(3);
        assertThat(seen).allSatisfy(id -> assertThat(id).hasSize(20));
    }

    /** 본문 JSON에서 기관거래고유번호만 꺼낸다. 파서를 끌어오지 않으려고 문자열로 자른다. */
    private static String institutionTxIdOf(String body) {
        String marker = "\"institutionTransactionUniqueNo\":\"";
        int start = body.indexOf(marker) + marker.length();
        return body.substring(start, body.indexOf('"', start));
    }
}
