package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/**
 * 아웃박스 줄의 우선순위·발송 키 스키마(설계 §5, V84).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class NotificationDeliveryRepositoryTest {

    private static final long USER = 6401L;
    private static final Instant NOW = Instant.parse("2026-12-05T00:00:00Z");

    @Autowired
    private NotificationDeliveryRepository repository;

    @Autowired
    private JdbcClient jdbcClient;

    @BeforeEach
    void setUp() {
        cleanUp();
        jdbcClient.sql("""
                INSERT INTO user (id, email, password_hash, nickname, encore_vibe_score,
                                  seller_status, role, point_balance, version,
                                  created_at, updated_at)
                VALUES (:id, 'outbox@repo.test', 'x', '아웃박스', 50, 'ACTIVE', 'USER', 0, 0, :now, :now)
                """)
                .param("id", USER).param("now", Utc.toDb(Instant.now())).update();
    }

    @AfterEach
    void cleanUp() {
        jdbcClient.sql("DELETE FROM notification_delivery WHERE user_id = :u").param("u", USER).update();
        jdbcClient.sql("DELETE FROM user WHERE id = :u").param("u", USER).update();
    }

    @Test
    @DisplayName("보낼 줄은 우선순위가 높은 것부터, 같으면 다음 시도 시각 오름차순이다")
    void findDueOrdersByPriorityThenAttemptTime() {
        Instant same = NOW.minusSeconds(60);
        Long early = save(0, NOW.minusSeconds(600)).getId();
        Long p0a = save(0, same).getId();
        Long p1 = save(1, same).getId();
        Long p0b = save(0, same).getId();

        List<Long> due = repository.findDue(NOW, 10);

        assertThat(due).hasSize(4);
        assertThat(due.get(0)).isEqualTo(p1);
        assertThat(due.get(1)).isEqualTo(early);
        assertThat(due.subList(2, 4)).containsExactlyInAnyOrder(p0a, p0b);
    }

    @Test
    @DisplayName("포기한 줄은 보낼 줄에 없다")
    void abandonedRowsAreNotDue() {
        Long live = save(0, NOW.minusSeconds(60)).getId();
        NotificationDelivery dead = save(0, NOW.minusSeconds(60));
        dead.failed(NOW, 1, NOW);
        repository.save(dead);

        assertThat(repository.findDue(NOW, 10)).containsExactly(live);
    }

    @Test
    @DisplayName("발송 키는 줄마다 다르고 NOT NULL이며 같은 키로 두 번 저장하면 거부된다")
    void deliveryKeyIsUniqueAndBackfilled() {
        NotificationDelivery a = save(0, NOW);
        NotificationDelivery b = save(0, NOW);

        assertThat(a.getDeliveryKey()).isNotNull().isNotEqualTo(b.getDeliveryKey());
        assertThat(repository.findByDeliveryKey(a.getDeliveryKey())).isPresent();
        String nullable = jdbcClient.sql("""
                SELECT is_nullable FROM information_schema.columns
                 WHERE table_schema = DATABASE() AND table_name = 'notification_delivery'
                   AND column_name = 'delivery_key'
                """).query(String.class).single();
        assertThat(nullable).isEqualTo("NO");

        NotificationDelivery dup = NotificationDelivery.create(
                USER, "WEB_PUSH", null, "제목", "본문", null, null, NOW, 0, a.getDeliveryKey());
        assertThatThrownBy(() -> repository.saveAndFlush(dup))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("문자 발송 기록 표가 있다")
    void smsSendAttemptTableExists() {
        Integer n = jdbcClient.sql("""
                SELECT COUNT(*) FROM information_schema.columns
                 WHERE table_schema = DATABASE() AND table_name = 'sms_send_attempt'
                """).query(Integer.class).single();
        assertThat(n).isEqualTo(6);
    }

    private NotificationDelivery save(int priority, Instant nextAttemptAt) {
        return repository.saveAndFlush(NotificationDelivery.create(
                USER, "WEB_PUSH", null, "제목", "본문", null, null, nextAttemptAt,
                priority, UUID.randomUUID().toString()));
    }

    @Test
    @DisplayName("채팅 합치기 갱신은 내용만 바꾸고 다음 시도 시각·횟수는 그대로 두며, 없는 줄이면 0건이다")
    void refreshContentKeepsNextAttemptAt() {
        Long id = repository.saveAndFlush(NotificationDelivery.create(USER, "WEB_PUSH", null, "새 메시지",
                "첫 메시지", "/chat/12", "CHAT_ROOM:12", NOW.plusSeconds(3), 0,
                UUID.randomUUID().toString())).getId();

        assertThat(repository.refreshContent(id, "새 메시지", "둘째 메시지", "/chat/12")).isEqualTo(1);
        assertThat(repository.refreshContent(id + 1_000_000, "x", "y", null)).isZero();

        NotificationDelivery row = repository.findById(id).orElseThrow();
        assertThat(row.getBody()).isEqualTo("둘째 메시지");
        assertThat(row.getNextAttemptAt()).isEqualTo(NOW.plusSeconds(3));
        assertThat(row.getAttemptCount()).isZero();
    }

    @Test
    @DisplayName("조건부 삭제는 읽은 뒤 내용이 바뀐 줄을 지우지 않는다(대소문자만 달라도), 경로가 NULL인 그대로인 줄은 지운다")
    void deleteIfUnchangedComparesContentByBytes() {
        NotificationDelivery chat = repository.saveAndFlush(NotificationDelivery.create(USER, "WEB_PUSH", null,
                "새 메시지", "ok", "/chat/12", "CHAT_ROOM:12", NOW, 0, UUID.randomUUID().toString()));
        NotificationDelivery plain = repository.saveAndFlush(NotificationDelivery.create(USER, "WEB_PUSH", null,
                "제목", "본문", null, null, NOW, 0, UUID.randomUUID().toString()));
        NotificationDelivery chatRead = repository.findById(chat.getId()).orElseThrow();
        NotificationDelivery plainRead = repository.findById(plain.getId()).orElseThrow();

        // 정렬(utf8mb4_0900_ai_ci)로는 같은 값이지만 바이트로는 다르다.
        repository.refreshContent(chat.getId(), "새 메시지", "OK", "/chat/12");

        assertThat(repository.deleteIfUnchanged(chatRead.getId(), chatRead.getNextAttemptAt(),
                chatRead.getAttemptCount(), chatRead.getTitle(), chatRead.getBody(), chatRead.getPath()))
                .isZero();
        assertThat(repository.deleteIfUnchanged(plainRead.getId(), plainRead.getNextAttemptAt(),
                plainRead.getAttemptCount(), plainRead.getTitle(), plainRead.getBody(), plainRead.getPath()))
                .isEqualTo(1);
        assertThat(repository.findById(chat.getId())).isPresent();
        assertThat(repository.findById(plain.getId())).isEmpty();
    }
}
