package com.getit.common.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/**
 * 보관 기간이 지난 멱등 레코드 정리(ERD §4.4).
 *
 * <p>ERD는 {@code idempotency_record}를 "보관 기간이 지난 행을 주기적으로 삭제하는 유일한 테이블"이라고 적고
 * {@code payment.idempotency_key}의 FK를 그 이유로 뺐는데, 지우는 코드가 없었다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class IdempotencyRecordPurgerTest {

    private static final long OWNER = 2L;

    @Autowired private IdempotencyService service;
    @Autowired private IdempotencyRecordRepository repository;
    @Autowired private IdempotencyRecordPurger purger;
    @Autowired private JdbcClient jdbc;

    @BeforeEach
    void setUp() {
        repository.deleteAll();
        jdbc.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, 'purge@getit.test', 'x', 'purge-test', NOW(6), NOW(6))
                ON DUPLICATE KEY UPDATE email = VALUES(email)
                """).param("id", OWNER).update();
    }

    @Test
    @DisplayName("30일이 지난 레코드만 지우고 그 안의 것은 남긴다")
    void purgesOnlyRecordsPastRetention() {
        String old = begin("purge-old");
        String recent = begin("purge-recent");
        jdbc.sql("UPDATE idempotency_record SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 31 DAY) WHERE id = :id")
                .param("id", old).update();
        jdbc.sql("UPDATE idempotency_record SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 29 DAY) WHERE id = :id")
                .param("id", recent).update();

        int purged = purger.purge(Instant.now());

        assertThat(purged).isEqualTo(1);
        assertThat(repository.findById(old)).isEmpty();
        assertThat(repository.findById(recent)).isPresent();
    }

    private String begin(String key) {
        IdempotencyOutcome outcome = service.begin(new IdempotencyScope(
                OWNER, "POST", "/api/orders/{orderId}/confirm", "ORDER:1", key, "CONFIRM_ORDER", "ORDER"),
                "c".repeat(64));
        String id = ((IdempotencyOutcome.Proceed) outcome).recordId();
        service.complete(id, 200, null, "{}");
        return id;
    }
}
