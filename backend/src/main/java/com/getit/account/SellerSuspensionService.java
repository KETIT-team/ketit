package com.getit.account;

import com.getit.common.time.Utc;
import com.getit.contract.ListingStateService;
import com.getit.contract.SellerSanctionService;
import java.time.Duration;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 확정된 위반을 판매 정지로 옮긴다({@code AP-ORDER-006}). 전이는 ERD §5.9가 정본이다.
 *
 * <p><b>{@code MANDATORY}다.</b> 분쟁 판정이 되돌아가면 제재도 함께 사라져야 한다.
 *
 * <p>{@code user}는 JPA로 저장하지 않는다. 엔티티로 쓰면 {@code version}이 올라가, 판매 정지와 아무 상관
 * 없는 프로필 저장이 409가 된다.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class SellerSuspensionService implements SellerSanctionService {

    private static final Duration FIRST = Duration.ofDays(7);
    private static final Duration SECOND = Duration.ofDays(30);

    private final JdbcClient jdbcClient;
    private final ListingStateService listingStateService;

    public SellerSuspensionService(JdbcClient jdbcClient, ListingStateService listingStateService) {
        this.jdbcClient = jdbcClient;
        this.listingStateService = listingStateService;
    }

    /**
     * 판매자 행을 <b>맨 먼저</b> 잠근다.
     *
     * <p>이 잠금이 두 가지를 지킨다. 같은 판매자의 분쟁 두 건이 동시에 판정돼도 둘 다 "이전 위반 0건"을
     * 읽지 않고, 정지가 커밋되기 전에 이 판매자의 새 매물이 끼어들지 않는다
     * ({@code SellerEligibilityReader}가 같은 행을 공유 잠금으로 읽는다).
     */
    @Override
    public void recordViolation(Long sellerId, Long disputeId, String type) {
        jdbcClient.sql("SELECT id FROM `user` WHERE id = :id FOR UPDATE")
                .param("id", sellerId).query(Long.class).single();

        // 잠금 읽기다. 잠금을 기다리는 사이 먼저 커밋된 위반까지 세어야 한다.
        int sequence = 1 + jdbcClient.sql("""
                        SELECT COALESCE(MAX(sequence_no), 0) FROM seller_violation
                        WHERE seller_id = :id FOR UPDATE
                        """)
                .param("id", sellerId).query(Integer.class).single();
        Instant until = suspendedUntil(sequence, Instant.now());

        jdbcClient.sql("""
                        INSERT INTO seller_violation
                            (seller_id, dispute_id, type, sequence_no, suspended_until, created_at)
                        VALUES (:seller, :dispute, :type, :sequence, :until, UTC_TIMESTAMP(6))
                        """)
                .param("seller", sellerId).param("dispute", disputeId).param("type", type)
                .param("sequence", sequence).param("until", Utc.toDb(until))
                .update();

        SellerStatus status = until == null
                ? SellerStatus.PERMANENTLY_SUSPENDED
                : SellerStatus.TEMPORARILY_SUSPENDED;
        jdbcClient.sql("""
                        UPDATE `user`
                        SET seller_status = :status, sell_suspended_until = :until, updated_at = UTC_TIMESTAMP(6)
                        WHERE id = :id
                        """)
                .param("status", status.name()).param("until", Utc.toDb(until)).param("id", sellerId)
                .update();

        listingStateService.suspendOnSale(sellerId);
    }

    /** 누적 횟수에 따른 정지 종료 시각. 세 번째부터는 끝이 없어 {@code null}이다. */
    private static Instant suspendedUntil(int sequence, Instant now) {
        return switch (sequence) {
            case 1 -> now.plus(FIRST);
            case 2 -> now.plus(SECOND);
            default -> null;
        };
    }
}
