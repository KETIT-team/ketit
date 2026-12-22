package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestAdmins;
import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 알림함 계약. 정본은 docs/api/account-api.md §7과 {@code ACC-NOTIF-001}이다.
 *
 * <p><b>조회가 읽음 처리를 하지 않는 것</b>과 <b>읽음이 자연 멱등인 것</b>이 요점이다. 둘 다
 * 값이 바뀌지 않았음을 확인해야 드러난다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class NotificationApiTest {

    private static final String DOMAIN = "@notify.test";
    private static final long OWNER = 6001L;
    private static final long OTHER = 6002L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    private String ownerToken;
    private String otherToken;
    private String adminToken;

    @BeforeEach
    void setUp() {
        insertUser(OWNER, "owner" + DOMAIN, "수신자");
        insertUser(OTHER, "other" + DOMAIN, "제삼자");
        ownerToken = tokenService.issueAccessToken(OWNER, Role.USER);
        otherToken = tokenService.issueAccessToken(OTHER, Role.USER);
        TestAdmins.grant(jdbcClient, OTHER);
        adminToken = tokenService.issueAccessToken(OTHER, Role.ADMIN);
    }

    @Test
    @DisplayName("목록은 최신순이고 unreadCount는 전체 안 읽은 수다 (AC-ACC-NOTIF-001)")
    void listIsNewestFirst() throws Exception {
        long old = insertNotification(OWNER, "SETTLEMENT_SUCCEEDED", "정산이 완료되었습니다", true, 3);
        long recent = insertNotification(OWNER, "AGENT_MATCHED", "자동구매가 체결되었습니다", false, 1);
        insertNotification(OWNER, "AGENT_MATCHED", "또 다른 체결", false, 2);
        insertNotification(OTHER, "AGENT_MATCHED", "남의 알림", false, 1);

        mockMvc.perform(get("/api/notifications").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].id").value(recent))
                .andExpect(jsonPath("$.items[0].readAt").value((Object) null))
                .andExpect(jsonPath("$.items[2].id").value(old))
                .andExpect(jsonPath("$.items[2].readAt").exists())
                .andExpect(jsonPath("$.unreadCount").value(2))
                .andExpect(jsonPath("$.hasNext").value(false));

        // 조회는 read_at을 쓰지 않는다 — 읽음은 명시적 호출로만 기록된다.
        assertThat(unreadCountOf(OWNER)).isEqualTo(2);
    }

    @Test
    @DisplayName("저장된 경로를 목록에 싣고, 경로 없이 저장된 옛 알림은 null이다 (account-api.md §7)")
    void listCarriesStoredPathOrNull() throws Exception {
        long legacy = insertNotification(OWNER, "SETTLEMENT_PAID", "옛 알림", false, 2);
        long withPath = insertNotification(OWNER, "OFFER_RECEIVED", "새 가격제안", false, 1);
        jdbcClient.sql("UPDATE notification SET path = '/tickets/77/offers' WHERE id = :id")
                .param("id", withPath).update();

        mockMvc.perform(get("/api/notifications").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(withPath))
                .andExpect(jsonPath("$.items[0].path").value("/tickets/77/offers"))
                .andExpect(jsonPath("$.items[1].id").value(legacy))
                // 키를 빼지 않고 null로 싣는다 — 화면이 "없음"과 "모름"을 가르지 않아도 된다.
                .andExpect(jsonPath("$.items[1].path").value((Object) null));
    }

    @Test
    @DisplayName("unreadOnly=true는 안 읽은 것만 남긴다. boolean이 아니면 422다 (account-api.md §7)")
    void unreadOnlyFilter() throws Exception {
        insertNotification(OWNER, "AGENT_MATCHED", "안 읽음", false, 1);
        insertNotification(OWNER, "SETTLEMENT_SUCCEEDED", "읽음", true, 2);

        mockMvc.perform(get("/api/notifications?unreadOnly=true")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].title").value("안 읽음"))
                .andExpect(jsonPath("$.unreadCount").value(1));

        mockMvc.perform(get("/api/notifications?unreadOnly=maybe")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("unreadOnly"));
    }

    @Test
    @DisplayName("스키마에 없는 쿼리 파라미터는 400이다 — 조용히 무시하지 않는다 (escrow §1.2)")
    void unknownQueryParameter() throws Exception {
        mockMvc.perform(get("/api/notifications?unread=true")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("커서로 다음 페이지를 이어 읽는다 (trade-api.md §1.3)")
    void cursorPaging() throws Exception {
        insertNotification(OWNER, "AGENT_MATCHED", "첫째", false, 2);
        long recent = insertNotification(OWNER, "AGENT_MATCHED", "둘째", false, 1);

        String first = mockMvc.perform(get("/api/notifications?limit=1")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(recent))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();

        mockMvc.perform(get("/api/notifications?limit=1&cursor=" + JsonPath.read(first, "$.nextCursor"))
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].title").value("첫째"))
                .andExpect(jsonPath("$.hasNext").value(false));

        mockMvc.perform(get("/api/notifications?limit=101")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("읽음 표시는 자연 멱등이다 — 처음 읽은 시각을 덮어쓰지 않는다 (AC-ACC-NOTIF-001)")
    void markReadIsIdempotent() throws Exception {
        long id = insertNotification(OWNER, "AGENT_MATCHED", "체결", false, 1);
        insertNotification(OWNER, "AGENT_MATCHED", "또 하나", false, 2);

        String first = mockMvc.perform(post("/api/notifications/" + id + "/read")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.readAt").exists())
                .andExpect(jsonPath("$.unreadCount").value(1))
                .andReturn().getResponse().getContentAsString();
        String readAt = JsonPath.read(first, "$.readAt");

        mockMvc.perform(post("/api/notifications/" + id + "/read")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.readAt").value(readAt))
                .andExpect(jsonPath("$.unreadCount").value(1));

        assertThat(unreadCountOf(OWNER)).isEqualTo(1);
    }

    @Test
    @DisplayName("전체 읽음은 본인의 표시 중인 알림만 한 번에 읽음 처리한다")
    void markAllRead() throws Exception {
        insertNotification(OWNER, "AGENT_MATCHED", "첫째", false, 1);
        insertNotification(OWNER, "AGENT_MATCHED", "둘째", false, 2);
        insertNotification(OTHER, "AGENT_MATCHED", "남의 알림", false, 1);

        mockMvc.perform(post("/api/notifications/read-all")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(0));

        assertThat(unreadCountOf(OWNER)).isZero();
        assertThat(unreadCountOf(OTHER)).isEqualTo(1);
    }

    @Test
    @DisplayName("삭제는 본인 알림함에서만 숨기고 반복 요청은 멱등이다")
    void dismissNotification() throws Exception {
        long id = insertNotification(OWNER, "AGENT_MATCHED", "숨길 알림", false, 1);

        mockMvc.perform(delete("/api/notifications/" + id)
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(0));
        mockMvc.perform(delete("/api/notifications/" + id)
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unreadCount").value(0));
        mockMvc.perform(get("/api/notifications")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));

        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM notification WHERE id = :id")
                .param("id", id).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("읽은 알림 삭제는 본인의 읽은 알림만 숨기고 안 읽은 것과 남의 것은 그대로 둔다 (AC-ACC-NOTIF-002)")
    void dismissAllRead() throws Exception {
        long readOne = insertNotification(OWNER, "SETTLEMENT_PAID", "읽은 첫째", true, 3);
        long readTwo = insertNotification(OWNER, "CHAT_MESSAGE_RECEIVED", "읽은 채팅", true, 2);
        long unreadOne = insertNotification(OWNER, "AGENT_MATCHED", "안 읽음", false, 1);
        long othersRead = insertNotification(OTHER, "SETTLEMENT_PAID", "남의 읽은 알림", true, 1);

        mockMvc.perform(post("/api/notifications/delete-read")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedCount").value(2))
                .andExpect(jsonPath("$.unreadCount").value(1));

        mockMvc.perform(get("/api/notifications").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(unreadOne))
                .andExpect(jsonPath("$.unreadCount").value(1));

        // 행은 지우지 않는다 — 단건 삭제와 같은 숨김이다.
        assertThat(isDismissed(readOne)).isTrue();
        assertThat(isDismissed(readTwo)).isTrue();
        assertThat(isDismissed(unreadOne)).isFalse();
        assertThat(isDismissed(othersRead)).isFalse();
        assertThat(unreadCountOf(OWNER)).isEqualTo(1);
    }

    @Test
    @DisplayName("숨길 읽은 알림이 없으면 200에 deletedCount 0이고, 토큰이 없으면 401이다 (AC-ACC-NOTIF-002)")
    void dismissAllReadWithNothingToDelete() throws Exception {
        long unreadOne = insertNotification(OWNER, "AGENT_MATCHED", "안 읽음", false, 1);

        mockMvc.perform(post("/api/notifications/delete-read")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedCount").value(0))
                .andExpect(jsonPath("$.unreadCount").value(1));
        assertThat(isDismissed(unreadOne)).isFalse();

        mockMvc.perform(post("/api/notifications/delete-read"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("타인의 알림은 403이고 ADMIN도 예외가 아니다 (§1.3)")
    void othersNotificationIsForbidden() throws Exception {
        long id = insertNotification(OWNER, "AGENT_MATCHED", "체결", false, 1);

        mockMvc.perform(post("/api/notifications/" + id + "/read")
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        // 관리자가 남의 알림을 읽음으로 바꾸면 그 회원은 못 본 알림을 읽은 것으로 본다.
        mockMvc.perform(post("/api/notifications/" + id + "/read")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isForbidden());

        assertThat(unreadCountOf(OWNER)).isEqualTo(1);
    }

    @Test
    @DisplayName("없는 알림은 404, 토큰 없으면 401이다 (account-api.md §7)")
    void notFoundAndUnauthenticated() throws Exception {
        mockMvc.perform(post("/api/notifications/999999/read")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOTIFICATION_NOT_FOUND"));
        mockMvc.perform(get("/api/notifications"))
                .andExpect(status().isUnauthorized());
    }

    // ---- 도우미 ---------------------------------------------------------

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, '$2a$10$notusedinthistest', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", nickname).update();
    }

    /** {@code minutesAgo}가 클수록 오래된 알림이다. */
    private long insertNotification(
            long userId, String type, String title, boolean read, int minutesAgo) {
        jdbcClient.sql("""
                INSERT INTO notification (user_id, type, ref_id, title, body, read_at, created_at)
                VALUES (:user, :type, 9107, :title, '본문', :readAt,
                        DATE_SUB(NOW(6), INTERVAL :minutes MINUTE))
                """)
                .param("user", userId).param("type", type).param("title", title)
                .param("readAt", read ? Utc.toDb(java.time.Instant.now()) : null)
                .param("minutes", minutesAgo)
                .update();
        return jdbcClient.sql("SELECT MAX(id) FROM notification").query(Long.class).single();
    }

    private long unreadCountOf(long userId) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM notification WHERE user_id = :id AND read_at IS NULL")
                .param("id", userId).query(Long.class).single();
    }

    private boolean isDismissed(long notificationId) {
        return jdbcClient.sql(
                        "SELECT COUNT(*) FROM notification WHERE id = :id AND dismissed_at IS NOT NULL")
                .param("id", notificationId).query(Long.class).single() == 1L;
    }
}
