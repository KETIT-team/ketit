package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import com.getit.contract.PointService;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 회원 정보를 저장하는 사이 다른 경로가 같은 행의 다른 컬럼을 바꾼 경우.
 *
 * <p>포인트 잔액·판매 정지·사진 삭제는 SQL로 바꾸고 {@code version}을 올리지 않는다. 그래서 낙관적 잠금이 이 겹침을
 * 잡지 못한다 — 엔티티가 바뀌지 않은 컬럼까지 쓰면 읽어 둔 옛값이 방금 커밋된 값을 덮는다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class UserLostUpdateTest {

    private static final long USER = 97151L;

    @Autowired private UserRepository users;
    @Autowired private PointService points;
    @Autowired private JdbcClient jdbc;
    @Autowired private PlatformTransactionManager transactionManager;

    @BeforeEach
    void setUp() {
        cleanUp();
        jdbc.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, profile_image_key, created_at, updated_at)
                VALUES (:id, 'lost-update@getit.test', 'x', '옛닉네임', 'old-photo', NOW(6), NOW(6))
                """).param("id", USER).update();
        newTransaction().executeWithoutResult(tx -> points.award(USER, 5_000, 1L));
    }

    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM point_transaction WHERE user_id = :id").param("id", USER).update();
        jdbc.sql("DELETE FROM `user` WHERE id = :id").param("id", USER).update();
    }

    @Test
    @DisplayName("닉네임을 저장하는 사이 쓴 포인트가 되살아나지 않는다")
    void spentPointsStaySpent() {
        whileSavingProfile(user -> user.changeNickname("새닉네임"), () -> points.redeem(USER, 5_000, 2L));

        assertThat(column("nickname")).isEqualTo("새닉네임");
        assertThat(column("point_balance")).isEqualTo("0");
    }

    @Test
    @DisplayName("사진을 올리는 사이 걸린 판매 정지가 풀리지 않는다")
    void suspensionStaysInForce() {
        whileSavingProfile(user -> user.changeProfileImageKey("new-photo"), () -> jdbc.sql(
                        "UPDATE `user` SET seller_status = 'PERMANENTLY_SUSPENDED' WHERE id = :id")
                .param("id", USER).update());

        assertThat(column("profile_image_key")).isEqualTo("new-photo");
        assertThat(column("seller_status")).isEqualTo("PERMANENTLY_SUSPENDED");
    }

    @Test
    @DisplayName("닉네임을 저장하는 사이 지운 사진이 되살아나지 않는다")
    void removedPhotoStaysRemoved() {
        whileSavingProfile(user -> user.changeNickname("새닉네임"), () -> users.clearProfileImageKey(USER));

        assertThat(column("profile_image_key")).isNull();
    }

    /** 회원을 읽은 뒤 저장하기 전에 {@code other}를 커밋한다. 순서가 고정돼 있어 매번 같은 겹침이 생긴다. */
    private void whileSavingProfile(Consumer<User> change, Runnable other) {
        newTransaction().executeWithoutResult(tx -> {
            User user = users.findById(USER).orElseThrow();
            newTransaction().executeWithoutResult(inner -> other.run());
            change.accept(user);
        });
    }

    private TransactionTemplate newTransaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    private String column(String name) {
        return jdbc.sql("SELECT " + name + " FROM `user` WHERE id = :id")
                .param("id", USER).query((rs, n) -> new String[] {rs.getString(1)}).single()[0];
    }
}
