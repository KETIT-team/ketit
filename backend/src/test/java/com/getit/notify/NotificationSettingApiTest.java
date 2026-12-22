package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.common.time.Utc;
import java.time.Instant;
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
import org.springframework.test.web.servlet.MockMvc;

/**
 * 채널 설정 API. 정본은 {@code ACC-PUSH-003}과 docs/api/account-api.md다.
 *
 * <p>요점 셋. <b>설정한 적이 없으면 sms는 false</b>이고, <b>응답에 웹 푸시가 없고</b>
 * (그 상태는 브라우저가 스스로 안다), <b>스키마에 없는 필드는 400</b>이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class NotificationSettingApiTest {

    private static final String DOMAIN = "@setting.test";
    private static final long OWNER = 6401L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    private String ownerToken;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, encore_vibe_score,
                                  seller_status, role, point_balance, version,
                                  created_at, updated_at)
                VALUES (:id, :email, 'x', '테스터', 50, 'ACTIVE', 'USER', 0, 0, :now, :now)
                """)
                .param("id", OWNER).param("email", "owner" + DOMAIN)
                .param("now", Utc.toDb(Instant.now()))
                .update();
        ownerToken = tokenService.issueAccessToken(OWNER, Role.USER);
    }

    @Test
    @DisplayName("설정한 적이 없으면 sms는 false이고 행도 만들지 않는다")
    void defaultsToOff() throws Exception {
        mockMvc.perform(get("/api/users/me/notification-settings")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sms").value(false));

        assertThat(countSettings()).isZero();
    }

    @Test
    @DisplayName("응답에 webPush 필드가 없다")
    void noWebPushField() throws Exception {
        mockMvc.perform(get("/api/users/me/notification-settings")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.webPush").doesNotExist());
    }

    @Test
    @DisplayName("켜면 다시 조회할 때 true다")
    void turnsOn() throws Exception {
        mockMvc.perform(patch("/api/users/me/notification-settings")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sms\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sms").value(true));

        mockMvc.perform(get("/api/users/me/notification-settings")
                        .header("Authorization", "Bearer " + ownerToken))
                .andExpect(jsonPath("$.sms").value(true));
    }

    @Test
    @DisplayName("행이 없는 회원이 꺼도 200이고 행은 정확히 1건, 값은 false다")
    void turnsOffWithNoExistingRow() throws Exception {
        mockMvc.perform(patch("/api/users/me/notification-settings")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sms\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sms").value(false));

        assertThat(countSettings()).isEqualTo(1L);
    }

    @Test
    @DisplayName("반복 PATCH는 행을 늘리지 않고 갱신한다")
    void repeatedPatchUpdatesRatherThanDuplicates() throws Exception {
        mockMvc.perform(patch("/api/users/me/notification-settings")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sms\":true}"))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/users/me/notification-settings")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sms\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sms").value(false));

        assertThat(countSettings()).isEqualTo(1L);
    }

    @Test
    @DisplayName("스키마에 없는 필드가 실리면 400이다")
    void unknownFieldIsBadRequest() throws Exception {
        mockMvc.perform(patch("/api/users/me/notification-settings")
                        .header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"sms\":true,\"email\":true}"))
                .andExpect(status().isBadRequest());
    }

    private long countSettings() {
        return jdbcClient.sql(
                "SELECT COUNT(*) FROM notification_channel_setting WHERE user_id = :id")
                .param("id", OWNER).query(Long.class).single();
    }
}
