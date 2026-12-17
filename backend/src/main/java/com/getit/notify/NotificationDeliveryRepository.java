package com.getit.notify;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationDeliveryRepository extends JpaRepository<NotificationDelivery, Long> {

    /**
     * 보낼 때가 된 줄의 PK를 오래된 순으로. 포기한 줄은 제외한다.
     *
     * <p>엔터티가 아니라 PK만 읽는다 — 앞 줄을 보내는 동안 내용이 바뀔 수 있어 줄마다 보내기
     * 직전에 다시 읽는다({@code AutoConfirmScheduler}와 같은 방식).
     *
     * <p><b>잠금이 없다.</b> 애플리케이션 인스턴스가 하나라는 전제가 설계 §5.2에 있다 — 인스턴스가
     * 둘이면 같은 행을 두 워커가 동시에 집어 중복 발송(웹 푸시·유료 SMS 모두)이 나간다. 인스턴스를 늘릴 일이 생기면 `FOR UPDATE SKIP LOCKED`나
     * `locked_until` 리스 컬럼을 추가해야 한다 — 이 브랜치는 그 잠금을 넣지 않는다.
     */
    @Query(value = """
            SELECT id FROM notification_delivery
             WHERE abandoned_at IS NULL AND next_attempt_at <= :now
             ORDER BY next_attempt_at
             LIMIT :limit
            """, nativeQuery = true)
    List<Long> findDue(@Param("now") Instant now, @Param("limit") int limit);

    Optional<NotificationDelivery> findByUserIdAndChannelAndDedupKey(
            Long userId, String channel, String dedupKey);

    /**
     * 같은 {@code dedupKey}로 몰린 요청을 새 행으로 쌓지 않고 대기 중인 줄의 내용만 최신으로
     * 바꾼다. 채팅방에 메시지가 연달아 와도 방마다 한 줄만 남는다.
     *
     * <p><b>엔터티를 고치지 않고 UPDATE로 바꾸는 이유가 있다.</b> 조회와 커밋 사이에 발송이 끝나면
     * 그 줄은 이미 없다. 엔터티를 고쳤다면 커밋할 때 낙관적 잠금 실패가 나 <b>채팅 메시지 저장까지
     * 되돌린다.</b> 여기서는 0이 돌아오고 호출자가 새 줄을 만든다.
     *
     * <p>{@code attemptCount}는 그대로 둔다. 이미 여러 번 실패한 묶음에 새 메시지가 도착하면 남은
     * 재시도만큼만 더 시도한다.
     *
     * @return 바꾼 줄 수. 그 사이 발송이 끝났거나 포기한 줄이면 0
     */
    @Modifying
    @Query("""
            UPDATE NotificationDelivery d
               SET d.title = :title, d.body = :body, d.path = :path, d.nextAttemptAt = :now
             WHERE d.id = :id AND d.dedupKey = :dedupKey
            """)
    int refresh(@Param("id") Long id, @Param("dedupKey") String dedupKey,
            @Param("title") String title, @Param("body") String body, @Param("path") String path,
            @Param("now") Instant now);

    /**
     * 보낸 뒤 결과를 적으려고 다시 잡는다. 읽었을 때의 {@code nextAttemptAt} 그대로인 줄만
     * 돌려준다 — {@link #refresh}가 이 값을 바꾸므로, 다르면 아직 보내지 않은 새 내용이다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM NotificationDelivery d WHERE d.id = :id AND d.nextAttemptAt = :readAt")
    Optional<NotificationDelivery> findUnchangedForUpdate(@Param("id") Long id,
            @Param("readAt") Instant readAt);
}
