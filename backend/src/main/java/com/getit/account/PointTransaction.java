package com.getit.account;

import com.getit.common.jpa.BaseCreatedAtEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * 포인트 원장 1행. 스키마 정본은 docs/erd/getit-erd.md §3.27이다.
 *
 * <p><b>이 엔터티는 읽기 전용이다.</b> 쓰기는 {@link PointLedgerService} 한 곳이 잔액과 함께 하므로
 * 세터를 두지 않는다. 원장 행은 수정·삭제되지 않는다.
 *
 * <p>잔액은 여기 합계가 아니라 {@code user.point_balance} 캐시가 준다. 둘이 어긋나면 캐시가
 * 틀린 것이고, 그 검증을 테스트가 한다.
 */
@Entity
@Table(name = "point_transaction")
public class PointTransaction extends BaseCreatedAtEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 적립은 양수, 사용은 음수다. */
    @Column(nullable = false)
    private int amount;

    /** {@code PENALTY_COMPENSATION}·{@code PURCHASE_REDEMPTION}·{@code REDEMPTION_REVERSED} 셋뿐이다. */
    @Column(nullable = false, length = 30)
    private String reason;

    /**
     * {@code reason}에 따라 {@code cancellation_penalty.id} 또는 {@code order.id}를 가리키는
     * 논리 참조다. <b>어느 쪽인지는 {@code reason}으로 판정한다</b> — 별도 타입 필드를 두지 않는다.
     */
    @Column(name = "ref_id", nullable = false)
    private Long refId;

    protected PointTransaction() {
    }

    public Long getId() {
        return id;
    }

    public int getAmount() {
        return amount;
    }

    public String getReason() {
        return reason;
    }

    public Long getRefId() {
        return refId;
    }
}
