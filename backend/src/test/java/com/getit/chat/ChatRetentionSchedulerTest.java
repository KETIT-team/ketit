package com.getit.chat;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import com.getit.contract.ChatRoomService;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * OFFER-CHAT-011의 파기 조건. 규칙마다 "지워지는 방 하나 + 그 규칙 때문에 남는 방 하나"를 둔다.
 *
 * <p>설정 조합은 대부분의 API 테스트와 같게 둔다 — 고유한 설정을 두면 Spring이 컨텍스트를 하나 더
 * 띄우고, 캐시에 쌓인 컨텍스트가 테스트 JVM 힙(기본 512MB)을 넘겨 전체 실행이 OOM으로 멈췄다.
 * 이 컨텍스트에서는 스케줄러도 돈다. 테스트 데이터는 고정 시각 {@link #NOW} 기준이라 실제 시각으로
 * 도는 스케줄러가 먼저 지우지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ChatRetentionSchedulerTest {
    static final long BUYER = 6801, SELLER = 6802, ADMIN = 6803;
    /** 기준 시각. DB·파기 판정 모두 이 값에서 센다. 실제 시각보다 뒤라 실제 스케줄러의 파기 대상이 아니다. */
    static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");

    @Autowired ChatRetentionScheduler scheduler;
    @Autowired ChatRoomService opening;
    @Autowired JdbcClient jdbc;
    @Autowired PaymentRepository payments;
    @Autowired OrderRepository orders;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ChatImageStorage storage;
    long nextSession = 6801;
    final List<Path> created = new ArrayList<>();

    @BeforeEach
    void setup() throws Exception {
        removeMine();
        for (long id : List.of(BUYER, SELLER, ADMIN)) {
            jdbc.sql("INSERT INTO `user` (id,email,password_hash,nickname,created_at,updated_at) VALUES (:id,:email,'unused',:nick,NOW(6),NOW(6))")
                    .param("id", id).param("email", id + "@retention.test").param("nick", "사용자" + id).update();
        }
        jdbc.sql("INSERT INTO performance(id,kopis_id,title,starts_on,ends_on,created_at,updated_at) VALUES (6801,'PF-RET','보관 공연','2026-01-01','2027-12-31',NOW(6),NOW(6))").update();
    }

    /**
     * 공용 컨텍스트라 다른 테스트의 행이 남아 있고, 다른 테스트는 테이블을 통째로 비운다. 그래서 테이블을 비우지 않고
     * 이 테스트가 만든 것만, 시작 전과 끝난 뒤 모두 지운다 — 끝나고 남긴 주문 행이 다른 테스트의 {@code DELETE FROM listing}을
     * 외래키로 막았다.
     */
    @AfterEach
    void removeMine() {
        String myRooms = "SELECT r.id FROM chat_room r JOIN listing l ON l.id = r.listing_id WHERE l.seller_id = " + SELLER;
        String myOrders = "SELECT id FROM `order` WHERE buyer_id = " + BUYER;
        for (String delete : List.of(
                "DELETE FROM admin_dispute_chat_audit WHERE admin_id = " + ADMIN + " OR room_id IN (" + myRooms + ")",
                "DELETE FROM dispute WHERE order_id IN (" + myOrders + ")",
                "DELETE i FROM chat_message_image i JOIN chat_message m ON m.id = i.message_id WHERE m.room_id IN (" + myRooms + ")",
                "DELETE FROM chat_message WHERE room_id IN (" + myRooms + ")",
                "DELETE FROM chat_room WHERE id IN (SELECT id FROM (" + myRooms + ") mine)",
                "DELETE FROM notification_delivery WHERE user_id IN (" + BUYER + "," + SELLER + "," + ADMIN + ")",
                "DELETE FROM notification WHERE user_id IN (" + BUYER + "," + SELLER + "," + ADMIN + ")",
                "DELETE FROM `order` WHERE buyer_id = " + BUYER,
                "DELETE FROM payment WHERE buyer_id = " + BUYER,
                "DELETE FROM listing WHERE seller_id = " + SELLER,
                "DELETE FROM performance_session WHERE performance_id = 6801",
                "DELETE FROM performance WHERE id = 6801",
                "DELETE FROM `user` WHERE id IN (" + BUYER + "," + SELLER + "," + ADMIN + ")")) {
            jdbc.sql(delete).update();
        }
    }

    /**
     * 방 하나를 만든다 — 회차·매물·주문·방, 이미지 메시지 한 건과 그 파일까지.
     * 두 참여자가 {@code deletedAgo} 전에 삭제한 상태로 둔다(null이면 그쪽은 삭제하지 않음).
     */
    Room room(String orderStatus, Instant sessionStartsAt, Duration buyerDeletedAgo, Duration sellerDeletedAgo) throws Exception {
        long session = nextSession++;
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (:id,6801,:startsAt,NOW(6))")
                // (공연, 시작 시각)이 유일하므로 방마다 몇 초씩 벌린다. 경계(23·25시간)에는 영향이 없다.
                .param("id", session).param("startsAt", Utc.toDb(sessionStartsAt.plusSeconds(session - 6800))).update();
        jdbc.sql("""
                INSERT INTO listing(seller_id,session_id,type,quantity,seat_type,seat_grade,delivery,price,face_value,status,created_at,updated_at)
                VALUES (:seller,:session,'NORMAL',1,'RESERVED','VIP','["PIN"]',100000,110000,'SOLD',NOW(6),NOW(6))
                """).param("seller", SELLER).param("session", session).update();
        long listing = jdbc.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
        var payment = payments.saveAndFlush(Payment.forHuman(listing, BUYER, null, 100000, 1, 0, "PIN", 0, "ret-" + UUID.randomUUID(), null, null));
        long order = orders.saveAndFlush(Order.paid(payment.getId(), listing, BUYER, null, 100000, 1, 0, 100000, "PIN")).getId();
        long room = new TransactionTemplate(transactions).execute(status -> opening.openForOrder(order, listing, BUYER));
        jdbc.sql("UPDATE `order` SET status = :status WHERE id = :id").param("status", orderStatus).param("id", order).update();
        jdbc.sql("INSERT INTO chat_message(room_id,sender_id,type,text,created_at) VALUES (:room,:sender,'IMAGE',NULL,NOW(6))")
                .param("room", room).param("sender", BUYER).update();
        long message = jdbc.sql("SELECT MAX(id) FROM chat_message").query(Long.class).single();
        Path file = Files.createDirectories(storage.root().resolve("retention-test-" + room)).resolve(message + "-0.png");
        Files.write(file, ChatApiTest.PNG);
        created.add(file);
        jdbc.sql("INSERT INTO chat_message_image(message_id,file_path,original_name,mime_type,size,created_at) VALUES (:m,:path,'a.png','image/png',9,NOW(6))")
                .param("m", message).param("path", file.toString()).update();
        jdbc.sql("UPDATE chat_room SET buyer_hidden_at = :buyer, seller_hidden_at = :seller WHERE id = :id")
                .param("buyer", buyerDeletedAgo == null ? null : Utc.toDb(NOW.minus(buyerDeletedAgo)))
                .param("seller", sellerDeletedAgo == null ? null : Utc.toDb(NOW.minus(sellerDeletedAgo)))
                .param("id", room).update();
        return new Room(room, order, file);
    }

    record Room(long id, long orderId, Path file) { }

    /** 실제 저장 위치를 쓰므로 만든 파일과 디렉터리를 치운다. */
    @AfterEach
    void removeFiles() throws Exception {
        for (Path file : created) {
            Files.deleteIfExists(file);
            Files.deleteIfExists(file.getParent());
        }
    }

    boolean exists(Room room) {
        return jdbc.sql("SELECT COUNT(*) FROM chat_room WHERE id = :id").param("id", room.id()).query(Long.class).single() == 1;
    }

    long messages(Room room) {
        return jdbc.sql("SELECT COUNT(*) FROM chat_message WHERE room_id = :id").param("id", room.id()).query(Long.class).single();
    }

    static final Duration DAYS_31 = Duration.ofDays(31), DAYS_29 = Duration.ofDays(29);
    static final Instant LONG_AGO = NOW.minus(60, ChronoUnit.DAYS);

    @Test
    void keepsRoomRestoredWhilePurgeIsSelectingCandidates() throws Exception {
        Room restored = room("CANCELLED", LONG_AGO, DAYS_31, DAYS_31);

        var purge = new TransactionTemplate(transactions).execute(status -> {
            jdbc.sql("UPDATE chat_room SET buyer_hidden_at = NULL WHERE id = :id")
                    .param("id", restored.id()).update();
            var pending = CompletableFuture.supplyAsync(() -> scheduler.purge(NOW));
            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.sql("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'chat_room'
                    """).query(Integer.class).single() > 0);
            return pending;
        });

        assertThat(purge.get(10, TimeUnit.SECONDS)).isZero();
        assertThat(exists(restored)).isTrue();
        assertThat(messages(restored)).isEqualTo(1);
        assertThat(restored.file()).exists();
    }

    @Test
    void purgesRowsAndImageFilesOnlyWhenBothSidesDeletedMoreThan30DaysAgo() throws Exception {
        Room both = room("CANCELLED", LONG_AGO, DAYS_31, DAYS_31);
        Room oneSide = room("CANCELLED", LONG_AGO, DAYS_31, null);
        Room recent = room("CANCELLED", LONG_AGO, DAYS_31, DAYS_29);

        scheduler.purge(NOW);

        assertThat(exists(both)).isFalse();
        assertThat(messages(both)).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_message_image i JOIN chat_message m ON m.id = i.message_id WHERE m.room_id IN (:a, :b)")
                .param("a", oneSide.id()).param("b", recent.id()).query(Long.class).single()).isEqualTo(2);
        // 행만 지우면 파일이 영원히 남는다. 커밋 뒤 파일도 지운다.
        assertThat(both.file()).doesNotExist();
        assertThat(exists(oneSide)).isTrue();
        assertThat(oneSide.file()).exists();
        assertThat(exists(recent)).isTrue();
    }

    /** 확정된 주문은 공연 시작 +24시간까지 분쟁을 걸 수 있다(ESCROW-STATE-006). 그 전에는 증빙을 지우지 않는다. */
    @Test
    void keepsAConfirmedOrdersChatUntilTheDisputeWindowCloses() throws Exception {
        Room windowOpen = room("CONFIRMED", NOW.minus(Duration.ofHours(23)), DAYS_31, DAYS_31);
        Room upcoming = room("CONFIRMED", NOW.plus(Duration.ofDays(60)), DAYS_31, DAYS_31);
        Room windowClosed = room("CONFIRMED", NOW.minus(Duration.ofHours(25)), DAYS_31, DAYS_31);

        scheduler.purge(NOW);

        assertThat(exists(windowOpen)).isTrue();
        assertThat(exists(upcoming)).isTrue();
        assertThat(upcoming.file()).exists();
        assertThat(exists(windowClosed)).isFalse();
    }

    /** 분쟁이 있었던 주문과 관리자가 열람한 방은 판정 근거라 남긴다. 두 규칙을 따로 본다. */
    @Test
    void keepsChatsTiedToADisputeOrAnAdminReview() throws Exception {
        Room disputed = room("REFUNDED", LONG_AGO, DAYS_31, DAYS_31);
        Room reviewed = room("REFUNDED", LONG_AGO, DAYS_31, DAYS_31);
        Room plain = room("REFUNDED", LONG_AGO, DAYS_31, DAYS_31);
        long resolved = dispute(disputed.orderId());
        // 관리자 열람 기록은 다른 주문의 분쟁을 가리키게 둔다 — 그래야 분쟁 규칙이 아니라 열람 규칙으로 남는다.
        jdbc.sql("INSERT INTO admin_dispute_chat_audit(dispute_id,room_id,admin_id,viewed_at) VALUES (:d,:r,:a,NOW(6))")
                .param("d", resolved).param("r", reviewed.id()).param("a", ADMIN).update();

        scheduler.purge(NOW);

        assertThat(exists(disputed)).isTrue();
        assertThat(disputed.file()).exists();
        assertThat(exists(reviewed)).isTrue();
        assertThat(exists(plain)).isFalse();
    }

    long dispute(long orderId) {
        jdbc.sql("""
                INSERT INTO dispute(order_id,reason,description,status,resolution,resolved_at,created_at,updated_at)
                VALUES (:o,'TICKET_NOT_DELIVERED','증빙 테스트','RESOLVED','BUYER_WON',NOW(6),NOW(6),NOW(6))
                """).param("o", orderId).update();
        return jdbc.sql("SELECT MAX(id) FROM dispute").query(Long.class).single();
    }
}
