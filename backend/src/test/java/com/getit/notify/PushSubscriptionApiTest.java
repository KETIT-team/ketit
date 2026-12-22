package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.common.time.Utc;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

/**
 * 구독 API 계약. 정본은 docs/api/account-api.md와 {@code ACC-PUSH-001}이다.
 *
 * <p>요점 넷. <b>공개키는 인증 없이 조회되고</b>, <b>같은 endpoint 재등록은 행을 늘리지 않고</b>,
 * <b>스키마에 없는 필드는 400</b>, <b>형식이 틀린 값은 422</b>다
 * ({@code escrow-order-requirements.md} §1.2).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "getit.scheduling.enabled=false",
        "getit.push.vapid.public-key=BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo",
        "getit.push.vapid.private-key=0_VWi7SefKJPtV9Vl5FzQCGgKL9Gx9u0QBl1F5GUES4",
        "getit.push.vapid.subject=https://j15b105.p.ssafy.io"
})
class PushSubscriptionApiTest {

    private static final String DOMAIN = "@push.test";
    private static final long OWNER = 6301L;
    private static final long OTHER = 6302L;
    private static final String ENDPOINT = "https://web.push.apple.com/abc123";
    private static final String INSTALLATION = "browser-installation-1";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    @Autowired
    private PushSubscriptionRepository subscriptions;

    private String ownerToken;
    private String otherToken;

    @BeforeEach
    void setUp() {
        insertUser(OWNER, "owner" + DOMAIN);
        insertUser(OTHER, "other" + DOMAIN);
        ownerToken = tokenService.issueAccessToken(OWNER, Role.USER);
        otherToken = tokenService.issueAccessToken(OTHER, Role.USER);
    }

    @Test
    @DisplayName("이미 지워진 구독을 또 지워도 예외가 나지 않는다(푸시 소비자 둘이 같은 죽은 구독을 만난 경우)")
    void deletingAlreadyDeletedSubscriptionIsHarmless() {
        Long id = subscriptions.save(PushSubscription.create(OWNER, ENDPOINT, "p256dh", "auth")).getId();

        assertThat(subscriptions.deleteIfPresent(id, ENDPOINT)).isEqualTo(1);
        assertThat(subscriptions.deleteIfPresent(id, ENDPOINT)).isZero();
        assertThat(subscriptions.existsByUserId(OWNER)).isFalse();
    }

    @Test
    @DisplayName("보내는 사이 같은 기기가 새 주소로 다시 구독했으면 옛 주소의 404·410으로 그 구독을 지우지 않는다 (ACC-PUSH-005)")
    void deadOldEndpointDoesNotDeleteRenewedSubscription() {
        PushSubscription subscription = PushSubscription.create(OWNER, ENDPOINT, "p256dh", "auth", INSTALLATION);
        Long id = subscriptions.save(subscription).getId();
        String renewed = "https://web.push.apple.com/renewed";
        jdbcClient.sql("UPDATE push_subscription SET endpoint = :endpoint WHERE id = :id")
                .param("endpoint", renewed).param("id", id).update();

        assertThat(subscriptions.deleteIfPresent(id, ENDPOINT)).isZero();
        assertThat(subscriptions.findByEndpoint(renewed)).isPresent();
    }

    @AfterEach
    void tearDown() {
        jdbcClient.sql("DELETE FROM push_subscription WHERE user_id IN (:a, :b)")
                .param("a", OWNER).param("b", OTHER).update();
        jdbcClient.sql("DELETE FROM user WHERE id IN (:a, :b)")
                .param("a", OWNER).param("b", OTHER).update();
    }

    @Test
    @DisplayName("공개키는 인증 없이 조회된다")
    void publicKeyIsPublic() throws Exception {
        mockMvc.perform(get("/api/push/vapid-public-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publicKey").value(
                        "BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo"));
    }

    @Test
    @DisplayName("같은 endpoint로 다시 등록하면 행이 늘지 않고 소유자만 바뀐다")
    void reRegisterIsIdempotent() throws Exception {
        register(ownerToken).andExpect(status().isNoContent());
        register(otherToken).andExpect(status().isNoContent());

        assertThat(countSubscriptions()).isEqualTo(1);
        assertThat(ownerOf(ENDPOINT)).isEqualTo(OTHER);
    }

    @Test
    @DisplayName("남의 구독은 해지할 수 없다 — 403이며 404로 숨기지 않는다")
    void cannotUnregisterOthers() throws Exception {
        register(ownerToken).andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/push/subscriptions?endpoint=" + ENDPOINT)
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isForbidden());

        assertThat(countSubscriptions()).isEqualTo(1);
    }

    @Test
    @DisplayName("관리자도 남의 구독은 해지할 수 없다 — 액터는 본인뿐이다")
    void adminCannotUnregisterOthers() throws Exception {
        register(ownerToken).andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/push/subscriptions?endpoint=" + ENDPOINT)
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(OTHER, Role.ADMIN)))
                .andExpect(status().isForbidden());

        assertThat(countSubscriptions()).isEqualTo(1);
    }

    @Test
    @DisplayName("구독 해지는 인증이 없으면 401이다")
    void unregisterWithoutAuthIsUnauthorized() throws Exception {
        register(ownerToken).andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/push/subscriptions?endpoint=" + ENDPOINT))
                .andExpect(status().isUnauthorized());

        assertThat(countSubscriptions()).isEqualTo(1);
    }

    @Test
    @DisplayName("해지 요청에 스키마에 없는 쿼리 파라미터가 실리면 400이다")
    void unregisterWithExtraQueryParamIsBadRequest() throws Exception {
        register(ownerToken).andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/push/subscriptions?endpoint=" + ENDPOINT + "&extra=1")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isBadRequest());

        assertThat(countSubscriptions()).isEqualTo(1);
    }

    @Test
    @DisplayName("본인 구독은 해지되고 행이 사라진다")
    void ownerCanUnregisterOwn() throws Exception {
        register(ownerToken).andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/push/subscriptions?endpoint=" + ENDPOINT)
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isNoContent());

        assertThat(countSubscriptions()).isEqualTo(0);
    }

    @Test
    @DisplayName("구독 등록은 인증이 없으면 401이다")
    void registerWithoutAuthIsUnauthorized() throws Exception {
        mockMvc.perform(post("/api/push/subscriptions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"endpoint":"%s","p256dh":"aGVsbG8","auth":"YXV0aA"}
                                """.formatted(ENDPOINT)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("같은 사용자가 같은 endpoint로 다시 등록해도 행이 늘지 않는다")
    void reRegisterBySameUserIsIdempotent() throws Exception {
        register(ownerToken).andExpect(status().isNoContent());
        register(ownerToken).andExpect(status().isNoContent());

        assertThat(countSubscriptions()).isEqualTo(1);
        assertThat(ownerOf(ENDPOINT)).isEqualTo(OWNER);
    }

    @Test
    @DisplayName("다른 회원이 쓰던 endpoint로 내 기기를 다시 등록하면 옛 구독을 지우고 넘겨받는다 (ACC-PUSH-005)")
    void takesOverEndpointWhileReplacingOwnSubscription() throws Exception {
        String shared = "https://web.push.apple.com/shared";
        register(ownerToken).andExpect(status().isNoContent());
        register(otherToken, shared).andExpect(status().isNoContent());

        // 회원의 옛 행 삭제와 상대 행의 소유자 변경이 한 트랜잭션에 있다. 변경이 삭제보다 먼저 나가면
        // (user_id, installation_id) 유니크에 걸려 409가 된다.
        register(ownerToken, shared).andExpect(status().isNoContent());

        assertThat(ownerOf(shared)).isEqualTo(OWNER);
        assertThat(countSubscriptions()).isZero();
    }

    @Test
    @DisplayName("같은 브라우저 설치의 endpoint가 바뀌면 기존 행을 교체한다")
    void replacesEndpointForSameInstallation() throws Exception {
        register(ownerToken).andExpect(status().isNoContent());
        String replacement = "https://web.push.apple.com/replacement";

        mockMvc.perform(post("/api/push/subscriptions")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"endpoint":"%s","p256dh":"bmV3","auth":"bmV3","installationId":"%s"}
                                """.formatted(replacement, INSTALLATION)))
                .andExpect(status().isNoContent());

        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM push_subscription WHERE user_id=:u")
                .param("u", OWNER).query(Long.class).single()).isEqualTo(1);
        assertThat(ownerOf(replacement)).isEqualTo(OWNER);
        assertThat(countSubscriptions()).isZero();
    }

    @Test
    @DisplayName("스키마에 없는 필드가 실리면 400이다")
    void unknownFieldIsBadRequest() throws Exception {
        mockMvc.perform(post("/api/push/subscriptions")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"endpoint":"%s","p256dh":"aGVsbG8","auth":"YXV0aA","extra":1}
                                """.formatted(ENDPOINT)))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("endpoint가 URL이 아니면 422다")
    void malformedEndpointIsUnprocessable() throws Exception {
        mockMvc.perform(post("/api/push/subscriptions")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"endpoint":"not-a-url","p256dh":"aGVsbG8","auth":"YXV0aA"}
                                """))
                .andExpect(status().isUnprocessableEntity());
    }

    /**
     * 서버가 이 주소로 직접 요청을 보낸다. 아무 주소나 받으면 회원이 서버를 시켜 내부망이나
     * 남의 서버를 부를 수 있다.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "https://127.0.0.1/push",
            "https://169.254.169.254/latest/meta-data",
            "https://push.example.com/abc",
            "https://fcm.googleapis.com.example.com/fcm/send/abc",
            "https://fcm.googleapis.com@example.com/fcm/send/abc",
            "https://member@fcm.googleapis.com/fcm/send/abc",
            "https://fcm.googleapis.com:8443/fcm/send/abc",
            "https://storage.googleapis.com/abc",
            "https://notpush.apple.com/abc",
            "http://web.push.apple.com/abc"
    })
    @DisplayName("브라우저 푸시 서비스 주소가 아니면 422이고 저장하지 않는다")
    void endpointOutsidePushServicesIsUnprocessable(String endpoint) throws Exception {
        registerEndpoint(endpoint)
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("endpoint"));

        assertThat(countSubscriptionsOf(OWNER)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://fcm.googleapis.com/fcm/send/abc",
            "https://updates.push.services.mozilla.com/wpush/v2/abc",
            "https://web.push.apple.com/abc",
            "https://wns2-sg2p.notify.windows.com/w/?token=abc"
    })
    @DisplayName("크롬·파이어폭스·사파리·엣지가 쓰는 푸시 서비스 주소는 등록된다")
    void knownPushServicesAreAccepted(String endpoint) throws Exception {
        registerEndpoint(endpoint).andExpect(status().isNoContent());

        assertThat(ownerOf(endpoint)).isEqualTo(OWNER);
    }

    @Test
    @DisplayName("발송하는 사이 브라우저가 새 주소로 바꿨으면 새 구독은 지우지 않는다")
    void goneResponseDoesNotDeleteReplacedSubscription() throws Exception {
        register(ownerToken).andExpect(status().isNoContent());
        String replacement = "https://web.push.apple.com/replacement";
        WebPushSender sender = mock(WebPushSender.class);
        when(sender.send(any(), anyString())).thenAnswer(sending -> {
            registerEndpoint(replacement).andExpect(status().isNoContent());
            return 410;
        });

        new WebPushChannel(subscriptions, sender, JsonMapper.builder().build()).send(OWNER,
                NotificationDelivery.create(OWNER, "WEB_PUSH", 1L, "제목", "본문", "/", null, Instant.now()));

        assertThat(ownerOf(replacement)).isEqualTo(OWNER);
    }

    @Test
    @DisplayName("p256dh가 컬럼 길이를 넘으면 422다 — 500이 아니다")
    void oversizedP256dhIsUnprocessable() throws Exception {
        String tooLong = "a".repeat(256);
        mockMvc.perform(post("/api/push/subscriptions")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"endpoint":"%s","p256dh":"%s","auth":"YXV0aA"}
                                """.formatted(ENDPOINT, tooLong)))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("auth가 컬럼 길이를 넘으면 422다 — 500이 아니다")
    void oversizedAuthIsUnprocessable() throws Exception {
        String tooLong = "a".repeat(65);
        mockMvc.perform(post("/api/push/subscriptions")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"endpoint":"%s","p256dh":"aGVsbG8","auth":"%s"}
                                """.formatted(ENDPOINT, tooLong)))
                .andExpect(status().isUnprocessableEntity());
    }

    private org.springframework.test.web.servlet.ResultActions registerEndpoint(String endpoint)
            throws Exception {
        return mockMvc.perform(post("/api/push/subscriptions")
                .header("Authorization", "Bearer " + ownerToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"endpoint":"%s","p256dh":"aGVsbG8","auth":"YXV0aA","installationId":"%s"}
                        """.formatted(endpoint, INSTALLATION)));
    }

    private long countSubscriptionsOf(long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM push_subscription WHERE user_id = :u")
                .param("u", userId).query(Long.class).single();
    }

    private org.springframework.test.web.servlet.ResultActions register(String token)
            throws Exception {
        return register(token, ENDPOINT);
    }

    private org.springframework.test.web.servlet.ResultActions register(String token, String endpoint)
            throws Exception {
        return mockMvc.perform(post("/api/push/subscriptions")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"endpoint":"%s","p256dh":"aGVsbG8","auth":"YXV0aA","installationId":"%s"}
                        """.formatted(endpoint, INSTALLATION)));
    }

    private long countSubscriptions() {
        return jdbcClient.sql("SELECT COUNT(*) FROM push_subscription WHERE endpoint = :e")
                .param("e", ENDPOINT).query(Long.class).single();
    }

    private long ownerOf(String endpoint) {
        return jdbcClient.sql("SELECT user_id FROM push_subscription WHERE endpoint = :e")
                .param("e", endpoint).query(Long.class).single();
    }

    private void insertUser(long id, String email) {
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, encore_vibe_score,
                                  seller_status, role, point_balance, version,
                                  created_at, updated_at)
                VALUES (:id, :email, 'x', :nickname, 50, 'ACTIVE', 'USER', 0, 0, :now, :now)
                """)
                .param("id", id).param("email", email).param("nickname", "테스터" + id)
                .param("now", Utc.toDb(Instant.now()))
                .update();
    }
}
