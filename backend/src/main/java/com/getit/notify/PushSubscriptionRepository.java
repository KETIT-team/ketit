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
     * 죽은 구독을 지운다. <b>PK가 아니라 주소로 지운다.</b> 발송하는 사이 브라우저가 같은 행을 새
     * 주소로 바꿨을 수 있고({@code ACC-PUSH-005}), PK로 지우면 방금 등록한 구독이 사라진다.
     */
    @Transactional
    @Modifying
    @Query("DELETE FROM PushSubscription s WHERE s.endpoint = :endpoint")
    int deleteByEndpoint(@Param("endpoint") String endpoint);
}
