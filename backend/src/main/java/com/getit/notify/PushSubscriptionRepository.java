package com.getit.notify;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, Long> {

    boolean existsByUserId(Long userId);

    List<PushSubscription> findByUserId(Long userId);

    Optional<PushSubscription> findByEndpoint(String endpoint);

    Optional<PushSubscription> findByUserIdAndInstallationId(Long userId, String installationId);

    /**
     * 죽은 구독을 지운다. 이미 없으면 0을 돌려주고 끝난다.
     *
     * <p>푸시 소비자가 여럿이라 같은 회원의 알림 두 건이 같은 죽은 구독을 동시에 만날 수 있다. 엔터티
     * 삭제({@code delete})는 늦은 쪽이 낙관적 잠금 예외로 실패하고, 그러면 발송 실패로 보고 5분 뒤 다시
     * 보내 살아 있는 다른 기기에 같은 알림이 두 번 간다.
     *
     * <p><b>보낸 그 주소일 때만 지운다.</b> 발송하는 사이 브라우저가 같은 행을 새 주소로 바꿨을 수
     * 있고({@code ACC-PUSH-005}), PK만으로 지우면 방금 등록한 살아 있는 구독이 사라진다.
     */
    /** 회원의 구독 전부. 호출자의 트랜잭션에서 돈다. 영속성 컨텍스트는 비우지 않는다 — 구독 엔터티를 들고 있는 호출자가 없다. */
    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM PushSubscription s WHERE s.userId = :userId")
    int deleteAllByUserId(@Param("userId") Long userId);

    @Transactional
    @Modifying
    @Query("DELETE FROM PushSubscription s WHERE s.id = :id AND s.endpoint = :endpoint")
    int deleteIfPresent(@Param("id") Long id, @Param("endpoint") String endpoint);
}
