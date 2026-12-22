package com.getit.chat;

import com.getit.common.time.Utc;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사용자가 삭제한 채팅을 보관 기간 뒤 파기한다(OFFER-CHAT-011).
 *
 * <p>파기 조건은 넷이다. 하나라도 어기면 남긴다.
 * <ul>
 *   <li>양쪽 참여자가 모두 삭제했고, 두 삭제 모두 30일보다 오래됐다. 한쪽이 아직 목록에 두고 있는 방은
 *       그 사람의 정상적인 대화 기록이다.</li>
 *   <li>주문이 {@code CONFIRMED}면 분쟁 접수 기간(공연 시작 +24시간, ESCROW-STATE-006)이 끝났다.
 *       확정된 주문도 그때까지 분쟁을 걸 수 있고, 거래 채팅은 그 증빙이다(ESCROW-DISPUTE-004).
 *       이 조건이 없을 때는 공연이 두 달 뒤인 거래에서 일찍 확정하고 양쪽이 채팅을 지우면
 *       분쟁을 걸기도 전에 증빙이 사라졌다. 취소·환불된 주문은 분쟁 대상이 아니라 보지 않는다.</li>
 *   <li>그 주문에 분쟁이 한 건도 없다. 판정이 끝난 분쟁도 기록의 근거로 남긴다.</li>
 *   <li>관리자가 분쟁에서 그 방의 채팅을 열람한 기록이 없다.</li>
 * </ul>
 *
 * <p>디스크의 첨부 이미지도 지운다. 행만 지우면 파일이 영원히 남는다. 파일은 커밋이 끝난 뒤에 지운다 —
 * 행 삭제가 롤백됐는데 파일만 사라지면 남은 행이 없는 파일을 가리킨다.
 */
@Component
public class ChatRetentionScheduler {
    static final Duration RETENTION = Duration.ofDays(30);
    /** 공연 시작 뒤 분쟁을 접수할 수 있는 기간. 규칙은 ESCROW-STATE-006이 정본이다. */
    static final Duration DISPUTE_WINDOW = Duration.ofHours(24);
    /** 한 번에 파기하는 방 수. 트랜잭션 하나가 끝없이 커지지 않게 하고, 남은 것은 다음 주기가 잇는다. */
    static final int BATCH = 500;

    private final JdbcClient jdbc;
    private final ChatImageStorage images;

    ChatRetentionScheduler(JdbcClient jdbc, ChatImageStorage images) {
        this.jdbc = jdbc;
        this.images = images;
    }

    @Scheduled(fixedDelayString = "${getit.scheduling.chat-retention-interval:PT1H}")
    @Transactional
    public void purgeExpiredDeletedRooms() {
        purge(Instant.now());
    }

    /** 파기한 방 수를 돌려준다. 시각을 받는 이유는 테스트가 경계를 고정하기 위해서다. */
    @Transactional
    public int purge(Instant now) {
        var retainedUntil = Utc.toDb(now.minus(RETENTION));
        // 복원·새 메시지가 바꾸는 방 행을 잠근 뒤 그 행의 최신 숨김 상태로 후보를 고른다.
        List<Long> rooms = jdbc.sql("""
                SELECT r.id FROM chat_room r
                JOIN `order` o ON o.id = r.order_id
                JOIN listing l ON l.id = r.listing_id
                JOIN performance_session s ON s.id = l.session_id
                WHERE r.buyer_hidden_at < :retainedUntil AND r.seller_hidden_at < :retainedUntil
                  AND (o.status <> 'CONFIRMED' OR s.starts_at < :disputableAfter)
                  AND NOT EXISTS (SELECT 1 FROM dispute d WHERE d.order_id = o.id)
                  AND NOT EXISTS (SELECT 1 FROM admin_dispute_chat_audit a WHERE a.room_id = r.id)
                ORDER BY r.id
                LIMIT :batch
                FOR UPDATE OF r
                """)
                .param("retainedUntil", retainedUntil)
                .param("disputableAfter", Utc.toDb(now.minus(DISPUTE_WINDOW)))
                .param("batch", BATCH)
                .query(Long.class).list();
        if (rooms.isEmpty()) return 0;
        List<String> files = jdbc.sql("""
                SELECT i.file_path FROM chat_message_image i
                JOIN chat_message m ON m.id = i.message_id
                WHERE m.room_id IN (:rooms)
                """).param("rooms", rooms).query(String.class).list();
        jdbc.sql("""
                DELETE i FROM chat_message_image i
                JOIN chat_message m ON m.id = i.message_id
                WHERE m.room_id IN (:rooms)
                """).param("rooms", rooms).update();
        jdbc.sql("DELETE FROM chat_message WHERE room_id IN (:rooms)").param("rooms", rooms).update();
        int deleted = jdbc.sql("""
                DELETE FROM chat_room WHERE id IN (:rooms)
                  AND buyer_hidden_at < :retainedUntil AND seller_hidden_at < :retainedUntil
                """).param("rooms", rooms).param("retainedUntil", retainedUntil).update();
        if (deleted != rooms.size()) {
            throw new IllegalStateException("파기 조건이 달라져 채팅 삭제를 되돌립니다.");
        }
        images.deleteAfterCommit(files);
        return deleted;
    }
}
