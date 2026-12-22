package com.getit.agent;

import com.getit.common.error.ApiException;
import com.getit.common.security.CurrentUserProvider;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 에이전트가 참조할 결제수단의 상태를 읽는다.
 *
 * <p>{@code payment_method}는 <b>BE-1이 쓰기를 소유</b>한다. 여기서는 읽기만 하며 값을 바꾸지
 * 않는다 — 읽기 전용 교차라 접점 인터페이스를 두지 않았다(`com.getit.contract` 패키지 설명 참조).
 *
 * <p>BE-1이 아직 {@code PaymentMethod} 엔티티를 만들지 않았으므로 {@link JdbcClient}로 필요한
 * 세 컬럼만 읽는다. <b>여기서 엔티티를 만들면 BE-1이 만들 때 충돌한다.</b>
 * BE-1의 결제수단 티켓({@code S15P21B105-40})이 끝나면 그쪽 저장소를 주입받도록 바꾼다.
 */
@Component
public class PaymentMethodReader {

    private final JdbcClient jdbcClient;
    private final CurrentUserProvider currentUserProvider;

    public PaymentMethodReader(JdbcClient jdbcClient, CurrentUserProvider currentUserProvider) {
        this.jdbcClient = jdbcClient;
        this.currentUserProvider = currentUserProvider;
    }

    /**
     * 에이전트가 쓸 수 있는 결제수단인지 확인한다.
     *
     * <p>세 단계로 갈린다 — 없으면 404, 남의 것이면 403(존재를 은닉하지 않는다),
     * 상태가 안 되면 409다. 마지막은 값 검증이 아니라 상태 검증이므로 422가 아니다(§3.2).
     *
     * <p><b>카드 한도나 결제 가능 금액을 조회하지 않는다</b>({@code AP-REG-002}). 한도는 체결
     * 시각의 승인 호출에서만 판단하며 초과는 {@code AP-PAY-004}의 명확한 실패로 다룬다.
     *
     * <p>통과하면 <b>그 자리에서 읽은 빌링키를 돌려준다.</b> 승인 직전에 다시 읽으면 그 사이
     * 행이 사라졌을 때 검증을 통과한 뒤에 예외가 나고, 값이 바뀌었을 때는 검증한 것과 다른
     * 카드로 청구한다. 필요 없는 쪽은 반환값을 버리면 된다.
     *
     * <p>공유 잠금으로 읽는다. 해지는 카드 행을 잠그고 그 카드를 쓰는 자동구매를 끝내는데, 여기서 그냥 읽으면 해지가
     * 끝나기 직전의 "사용 가능"을 보고 해지된 카드를 새로 물린다. 잠가 두면 한쪽이 끝난 뒤의 상태를 본다.
     *
     * @param paymentMethodId 확인할 결제수단
     * @return {@code payment_method.billing_key}. <b>응답·로그에 절대 싣지 않는다</b>
     *         (trade-api.md §1.8)
     * @throws ApiException 404 {@code PAYMENT_METHOD_NOT_FOUND} / 403 {@code FORBIDDEN}
     *                      / 409 {@code PAYMENT_METHOD_INVALID}
     */
    public String requireUsable(Long paymentMethodId) {
        Row row = jdbcClient.sql("""
                        SELECT user_id,
                               status,
                               billing_key,
                               revocation_requested_at IS NOT NULL AS revocation_pending
                        FROM payment_method
                        WHERE id = :id
                        FOR SHARE
                        """)
                .param("id", paymentMethodId)
                .query((rs, n) -> new Row(
                        rs.getLong("user_id"),
                        rs.getString("status"),
                        rs.getString("billing_key"),
                        rs.getBoolean("revocation_pending")))
                .optional()
                .orElseThrow(AgentErrors::paymentMethodNotFound);

        // 남의 결제수단은 존재를 숨기지 않고 403이다(escrow-order-requirements.md §1.2 (c)).
        currentUserProvider.requireOwner(row.userId());

        boolean usable = "ACTIVE".equals(row.status())
                && row.billingKey() != null
                && !row.revocationPending();
        if (!usable) {
            throw AgentErrors.paymentMethodInvalid();
        }
        return row.billingKey();
    }

    /** 응답 표현에 싣는 결제수단 요약. 빌링키는 절대 포함하지 않는다(trade-api.md §1.8). */
    public Optional<Summary> findSummary(Long paymentMethodId) {
        return jdbcClient.sql("SELECT id, alias, masked_number, status FROM payment_method WHERE id = :id")
                .param("id", paymentMethodId)
                .query((rs, n) -> new Summary(
                        rs.getLong("id"),
                        rs.getString("alias"),
                        rs.getString("masked_number"),
                        rs.getString("status")))
                .optional();
    }

    /**
     * 승인 호출에 쓸 빌링키. <b>응답에 절대 싣지 않는다</b> — 이 값을 가진 쪽은 임의 금액을
     * 청구할 수 있다(trade-api.md §1.8).
     *
     * <p>해지된 결제수단도 그대로 읽는다. 이미 선점이 커밋된 결제의 승인을 해지가 취소하지는
     * 않기 때문이다 — 지연 해지는 진행 중 결제가 끝난 뒤에 마무리된다(SEQ-12).
     */
    public Optional<String> findBillingKey(Long paymentMethodId) {
        return jdbcClient.sql("SELECT billing_key FROM payment_method WHERE id = :id")
                .param("id", paymentMethodId)
                .query(String.class)
                .optional();
    }

    private record Row(long userId, String status, String billingKey, boolean revocationPending) {
    }

    /** 사용자에게 보여도 되는 결제수단 필드만 담는다. */
    public record Summary(Long id, String alias, String maskedNumber, String status) {
    }
}
