package com.getit.billing;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 판매자로서 아직 카드가 필요한지 읽는다({@code ESCROW-PT-001}).
 *
 * <p>판매자가 거래를 취소하거나 분쟁에서 지면 등록 카드로 페널티를 청구한다. 그 전에 마지막 카드를 해지할 수 있으면
 * 페널티를 피하고 구매자는 보상을 받지 못한다. {@code listing}·{@code order}·{@code cancellation_penalty}의 쓰기
 * 소유자는 따로 있어 여기서는 읽기만 한다.
 */
@Component
public class SellerObligationReader {

    private final JdbcClient jdbcClient;

    public SellerObligationReader(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * 이 카드가 페널티를 청구할 수 있는 마지막 카드인데 판매가 아직 끝나지 않았으면 참이다.
     *
     * <p>호출자가 이 회원의 카드를 모두 잠근 상태다({@link PaymentMethodRepository#lockActiveIdsOf}). 매물 등록·재공개도
     * 쓸 카드를 잠그고 확인하므로({@code SellerEligibilityReader}), 해지와 겹쳐도 늦은 쪽이 상대의 결과를 보고 물러난다.
     */
    public boolean isLastCardForOpenSale(Long userId, Long paymentMethodId) {
        return jdbcClient.sql("""
                        SELECT NOT EXISTS (
                                   SELECT 1 FROM payment_method
                                   WHERE user_id = :user AND id <> :card AND status = 'ACTIVE'
                                     AND billing_key IS NOT NULL AND revocation_requested_at IS NULL)
                           AND (EXISTS (
                                   SELECT 1 FROM listing
                                   WHERE seller_id = :user AND deleted_at IS NULL
                                     AND status IN ('AVAILABLE', 'RESERVED', 'PAYMENT_PENDING'))
                             OR EXISTS (
                                   SELECT 1 FROM `order` o JOIN listing l ON l.id = o.listing_id
                                   WHERE l.seller_id = :user AND o.status IN ('PAID', 'TICKET_SENT', 'DISPUTED'))
                             OR EXISTS (
                                   SELECT 1 FROM cancellation_penalty
                                   WHERE seller_id = :user AND status IN ('REQUESTED', 'UNKNOWN')))
                        """)
                .param("user", userId)
                .param("card", paymentMethodId)
                .query(Boolean.class)
                .single();
    }
}
