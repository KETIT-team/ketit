package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.contract.AccountAuthGateway;
import com.getit.contract.AccountAuthGateway.AccountHolder;
import com.getit.contract.AccountAuthGateway.CheckResult;
import com.getit.contract.ProviderOutcome;
import com.jayway.jsonpath.JsonPath;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 가입 시 데모 계좌 자동 개설({@code S15P21B105-248}).
 *
 * <p>지키려는 것은 둘이다. <b>계좌가 생기는 것</b>과, <b>계좌를 못 만들어도 가입은 성공하는
 * 것.</b> 두 번째가 본질이다 — 부가 기능의 실패가 회원 생성을 되돌리면 안 된다.
 *
 * <p>제공자는 {@link AccountAuthGateway} 하나로 막는다. SSAFY 실호출 형식은
 * {@code SsafyAccountAuthGatewayTest}가 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubOctomoConfig.class})
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class AutoLinkedAccountApiTest {

    private static final String DOMAIN = "@autoacct.test";
    private static final String PHONE_PREFIX = "0102600";
    private static final String PASSWORD = "getit-demo-2026";

    private static final String USER_KEY = "auto-user-key";
    private static final String ACCOUNT_NO = "0019264441432846";
    private static final String AUTH_CODE = "1219";

    @Autowired MockMvc mockMvc;
    @Autowired JdbcClient jdbcClient;
    @Autowired OctomoClient octomoClient;
    @MockitoBean AccountAuthGateway gateway;

    private StubOctomoClient stub() {
        return (StubOctomoClient) octomoClient;
    }

    @BeforeEach
    @AfterEach
    void resetStub() {
        stub().reset();
    }

    /** 제공자가 전부 정상일 때. 사람이 손으로 하는 것과 같은 경로를 그대로 탄다. */
    private void gatewaySucceeds() {
        when(gateway.ensureUserKey(anyString())).thenReturn(USER_KEY);
        when(gateway.openDemoAccount(USER_KEY)).thenReturn(Optional.of(ACCOUNT_NO));
        when(gateway.lookupHolder(USER_KEY, ACCOUNT_NO))
                .thenReturn(Optional.of(new AccountHolder("001", "김구매")));
        when(gateway.openAuth(eq(USER_KEY), anyString(), eq(ACCOUNT_NO), eq("GETIT")))
                .thenReturn(ProviderOutcome.SUCCEEDED);
        when(gateway.findAuthCode(USER_KEY, ACCOUNT_NO, "GETIT"))
                .thenReturn(Optional.of(AUTH_CODE));
        when(gateway.checkAuth(eq(USER_KEY), anyString(), eq(ACCOUNT_NO), eq("GETIT"), eq(AUTH_CODE)))
                .thenReturn(new CheckResult(ProviderOutcome.SUCCEEDED, null));
    }

    @Test
    @DisplayName("가입이 끝나면 인증 완료된 연결계좌 1건이 생긴다")
    void signupOpensAndVerifiesOneAccount() throws Exception {
        gatewaySucceeds();
        long userId = signUp("auto01" + DOMAIN, PHONE_PREFIX + "0001", "자동계좌일");

        assertThat(verifiedCount(userId)).isEqualTo(1);
        assertThat(accountNoOf(userId)).isEqualTo(ACCOUNT_NO);
        // 예금주·은행코드의 정본은 제공자 응답이다(AC-ACC-BANK-002) — 우리가 넣은 자리표시자가 아니다.
        assertThat(holderNameOf(userId)).isEqualTo("김구매");

        // 1원 송금·검증에 마커가 남는다. 자동 경로라고 규율이 빠지지 않는다.
        assertThat(markerCount(userId)).isEqualTo(2);
    }

    @Test
    @DisplayName("제공자가 터져도 가입은 성공하고 회원이 남는다")
    void signupSucceedsWhenProviderFails() throws Exception {
        when(gateway.ensureUserKey(anyString()))
                .thenThrow(new IllegalStateException("제공자 장애"));

        long userId = signUp("auto02" + DOMAIN, PHONE_PREFIX + "0002", "자동계좌이");

        assertThat(userId).isPositive();
        assertThat(verifiedCount(userId)).isZero();
    }

    @Test
    @DisplayName("계좌를 못 열면 연결계좌 행을 만들지 않고 1원도 보내지 않는다")
    void skipsEntirelyWhenAccountCannotBeOpened() throws Exception {
        when(gateway.ensureUserKey(anyString())).thenReturn(USER_KEY);
        when(gateway.openDemoAccount(USER_KEY)).thenReturn(Optional.empty());

        long userId = signUp("auto03" + DOMAIN, PHONE_PREFIX + "0003", "자동계좌삼");

        assertThat(rowCount(userId)).isZero();
        verify(gateway, never()).openAuth(anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("인증코드를 못 읽으면 인증 대기 행으로 남겨 사용자가 끝낼 수 있게 한다")
    void leavesPendingWhenAuthCodeIsUnreadable() throws Exception {
        gatewaySucceeds();
        when(gateway.findAuthCode(USER_KEY, ACCOUNT_NO, "GETIT")).thenReturn(Optional.empty());

        long userId = signUp("auto04" + DOMAIN, PHONE_PREFIX + "0004", "자동계좌사");

        assertThat(rowCount(userId)).isEqualTo(1);
        assertThat(verifiedCount(userId)).isZero();
        verify(gateway, never())
                .checkAuth(anyString(), anyString(), anyString(), anyString(), anyString());
    }

    // ---- 도우미 ---------------------------------------------------------

    private long signUp(String email, String phone, String nickname) throws Exception {
        long ticket = verifiedTicket(phone);
        String body = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","nickname":"%s",\
                                "phoneVerificationId":%d,"code":"%s"}"""
                                .formatted(email, PASSWORD, nickname, ticket, codeOf(ticket))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").exists())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.id")).longValue();
    }

    private long verifiedTicket(String phone) throws Exception {
        String body = mockMvc.perform(post("/api/phone-verifications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"phoneNumber":"%s","purpose":"SIGNUP"}""".formatted(phone)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        stub().deliver(phone, JsonPath.read(body, "$.code"));
        long id = ((Number) JsonPath.read(body, "$.id")).longValue();
        mockMvc.perform(post("/api/phone-verifications/" + id + "/check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"%s\"}".formatted(codeOf(id))))
                .andExpect(status().isOk());
        return id;
    }

    private String codeOf(long verificationId) {
        return jdbcClient.sql("SELECT code FROM phone_verification WHERE id = :id")
                .param("id", verificationId).query(String.class).single();
    }

    private int rowCount(long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM linked_account WHERE user_id = :u")
                .param("u", userId).query(Integer.class).single();
    }

    private int verifiedCount(long userId) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM linked_account WHERE user_id = :u AND verified_at IS NOT NULL")
                .param("u", userId).query(Integer.class).single();
    }

    private String accountNoOf(long userId) {
        return jdbcClient.sql("SELECT account_no FROM linked_account WHERE user_id = :u")
                .param("u", userId).query(String.class).single();
    }

    private String holderNameOf(long userId) {
        return jdbcClient.sql("SELECT holder_name FROM linked_account WHERE user_id = :u")
                .param("u", userId).query(String.class).single();
    }

    private int markerCount(long userId) {
        return jdbcClient.sql("""
                        SELECT COUNT(*) FROM financial_operation
                        WHERE owner_type = 'LINKED_ACCOUNT'
                          AND owner_id IN (SELECT id FROM linked_account WHERE user_id = :u)
                        """).param("u", userId).query(Integer.class).single();
    }
}
