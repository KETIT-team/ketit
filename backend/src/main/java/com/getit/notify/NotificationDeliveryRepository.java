package com.getit.notify;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationDeliveryRepository extends JpaRepository<NotificationDelivery, Long> {

    /**
     * 보낼 때가 된 줄의 PK를 우선순위 높은 순, 같으면 오래된 순으로. 포기한 줄은 제외한다.
     *
     * <p>엔터티가 아니라 PK만 읽는다 — 줄마다 자기 트랜잭션에서 다시 읽어 처리하므로
     * 여기서 영속 상태를 들고 나갈 이유가 없다({@code AutoConfirmScheduler}와 같은 방식).
     *
     * <p><b>잠금이 없다.</b> 애플리케이션 인스턴스가 하나라는 전제가 설계 §5.2에 있다 — 인스턴스가
     * 둘이면 같은 행을 두 워커가 동시에 집어 중복 발송(웹 푸시·유료 SMS 모두)이 나가고, 진 쪽의
     * delete가 이미 없는 행을 지우려다 낙관적 잠금 실패로 걸려 정상 발송이 실패로 기록되며
     * `abandoned_at`을 조기에 태울 수 있다. 인스턴스를 늘릴 일이 생기면 `FOR UPDATE SKIP LOCKED`나
     * `locked_until` 리스 컬럼을 추가해야 한다 — 이 브랜치는 그 잠금을 넣지 않는다.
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
}
