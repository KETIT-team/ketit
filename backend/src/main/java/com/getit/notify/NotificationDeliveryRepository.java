package com.getit.notify;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface NotificationDeliveryRepository extends JpaRepository<NotificationDelivery, Long> {

    /**
     * 보낼 때가 된 줄의 PK를 우선순위 높은 순, 같으면 오래된 순으로. 포기한 줄은 제외한다.
     * {@link OutboxRelay}(전송 방식 {@code rabbit})와 {@link NotificationDeliveryWorker}({@code db})가 쓴다.
     *
     * <p>엔터티가 아니라 PK만 읽는다 — 호출자가 필요한 만큼 다시 읽는다(릴레이는 한 배치를 한 번에,
     * DB 일꾼은 줄마다 자기 트랜잭션에서).
     *
     * <p><b>잠금이 없다.</b> 애플리케이션 인스턴스가 하나라는 전제(설계 2026-12-05 §10)에 기댄다 —
     * 인스턴스가 둘이면 두 릴레이가 같은 줄을 함께 발행해 중복 발송(웹 푸시·유료 SMS 모두)이 나간다.
     * 인스턴스를 늘릴 일이 생기면 {@code FOR UPDATE SKIP LOCKED}나 {@code locked_until} 리스 컬럼을
     * 추가해야 한다 — 이 브랜치는 그 잠금을 넣지 않는다.
     */
    @Query(value = """
            SELECT id FROM notification_delivery
             WHERE abandoned_at IS NULL AND next_attempt_at <= :now
             ORDER BY priority DESC, next_attempt_at
             LIMIT :limit
            """, nativeQuery = true)
    List<Long> findDue(@Param("now") Instant now, @Param("limit") int limit);

    Optional<NotificationDelivery> findByUserIdAndChannelAndDedupKey(
            Long userId, String channel, String dedupKey);

    Optional<NotificationDelivery> findByDeliveryKey(String deliveryKey);

    /**
     * 채팅 합치기 갱신(설계 §6.5). 줄의 내용만 바꾸고 {@code next_attempt_at}은 미루지 않는다.
     *
     * <p>엔터티 더티 체킹을 쓰지 않는다. 갱신하려고 찾은 줄을 그 사이 릴레이가 지웠다면 커밋 때
     * {@code UPDATE}가 0건이 되어 낙관적 잠금 실패로 호출자(채팅 전송) 트랜잭션이 깨진다. 이 조건부
     * 갱신은 0건을 돌려줄 뿐이고, 호출자가 새 줄을 만든다. 갱신한 행의 잠금은 커밋까지 쥐므로, 갱신이
     * 1건이면 릴레이가 그 줄을 옛 내용으로 지울 수 없다({@link #deleteIfUnchanged}).
     *
     * @return 갱신한 행 수(0 또는 1)
     */
    @Transactional
    @Modifying
    @Query(value = """
            UPDATE notification_delivery
               SET title = :title, body = :body, path = :path
             WHERE id = :id AND abandoned_at IS NULL
            """, nativeQuery = true)
    int refreshContent(@Param("id") Long id, @Param("title") String title, @Param("body") String body,
            @Param("path") String path);

    /**
     * 릴레이가 읽은 뒤 바뀌지 않은 줄만 지운다. 그 사이 바뀌었다면 0건이 삭제되고 그 줄은 나중에 다시
     * 나간다(중복은 있어도 유실은 없다).
     * <ul>
     *   <li>소비자가 {@code DeliveryRescheduler}로 줄을 되돌렸다: {@code next_attempt_at}이 움직였거나
     *       {@code abandoned_at}이 찍혔다.
     *   <li>채팅 합치기가 내용을 바꿨다({@link #refreshContent}): 제목·본문·경로가 읽은 값과 다르다. 릴레이는
     *       옛 내용을 보냈으므로 지우면 가장 최근 메시지의 푸시가 나가지 않는다. 비교는 바이트 단위다 —
     *       컬럼 정렬(utf8mb4_0900_ai_ci)은 대소문자·악센트를 같게 본다.
     * </ul>
     */
    @Transactional
    @Modifying
    @Query(value = """
            DELETE FROM notification_delivery
             WHERE id = :id AND next_attempt_at = :nextAttemptAt
               AND attempt_count = :attemptCount AND abandoned_at IS NULL
               AND CAST(title AS BINARY) = CAST(:title AS BINARY)
               AND CAST(body AS BINARY) = CAST(:body AS BINARY)
               AND CAST(path AS BINARY) <=> CAST(:path AS BINARY)
            """, nativeQuery = true)
    int deleteIfUnchanged(@Param("id") Long id, @Param("nextAttemptAt") Instant nextAttemptAt,
            @Param("attemptCount") int attemptCount, @Param("title") String title,
            @Param("body") String body, @Param("path") String path);

    /**
     * 전송 방식이 {@code db}일 때 발송 결과를 적으려고 다시 잡는다. 읽은 뒤 바뀌지 않은 줄만 잠가
     * 돌려준다 — 비교 기준은 {@link #deleteIfUnchanged}와 같다. 보내는 동안 같은 채팅방의 새 메시지로
     * 내용이 바뀌었으면({@link #refreshContent}) 비어 있고, 그 줄은 다음 주기에 새 내용으로 나간다.
     */
    @Query(value = """
            SELECT * FROM notification_delivery
             WHERE id = :id AND next_attempt_at = :nextAttemptAt
               AND attempt_count = :attemptCount AND abandoned_at IS NULL
               AND CAST(title AS BINARY) = CAST(:title AS BINARY)
               AND CAST(body AS BINARY) = CAST(:body AS BINARY)
               AND CAST(path AS BINARY) <=> CAST(:path AS BINARY)
             FOR UPDATE
            """, nativeQuery = true)
    Optional<NotificationDelivery> findUnchangedForUpdate(@Param("id") Long id,
            @Param("nextAttemptAt") Instant nextAttemptAt, @Param("attemptCount") int attemptCount,
            @Param("title") String title, @Param("body") String body, @Param("path") String path);
}
