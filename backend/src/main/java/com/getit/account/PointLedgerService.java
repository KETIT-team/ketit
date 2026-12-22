package com.getit.account;

import com.getit.common.error.ApiException;
import com.getit.contract.PointService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 포인트 원장과 잔액 캐시를 함께 쓰는 <b>유일한 곳</b>이다({@code ESCROW-PT-003}·{@code ESCROW-PT-005}).
 *
 * <p><b>{@code MANDATORY}다.</b> 포인트는 결제·환불·페널티 확정의 일부라 혼자 커밋되면 안 된다.
 * 트랜잭션 없이 부르면 조용히 새로 여는 대신 예외를 던져, 그 실수가 테스트에서 드러나게 한다.
 *
 * <p><b>JPA가 아니라 SQL로 쓴다.</b> 잔액 차감은 "읽고, 빼고, 저장"이 아니라 조건부 UPDATE 한 문장이어야
 * 동시에 두 번 써도 음수가 되지 않는다. 엔티티로 저장하면 {@code user.version}도 함께 올라가, 포인트가
 * 들어온 것만으로 열어 둔 프로필 저장이 409가 된다.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class PointLedgerService implements PointService {

    private final JdbcClient jdbcClient;

    public PointLedgerService(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void award(Long userId, int amount, Long refId) {
        move(userId, requireNotNegative(amount), "PENALTY_COMPENSATION", refId);
    }

    @Override
    public void redeem(Long userId, int amount, Long orderId) {
        move(userId, -requireNotNegative(amount), "PURCHASE_REDEMPTION", orderId);
    }

    @Override
    public void reverseRedemption(Long userId, int amount, Long orderId) {
        move(userId, requireNotNegative(amount), "REDEMPTION_REVERSED", orderId);
    }

    @Override
    public void lockBalance(Long userId) {
        jdbcClient.sql("SELECT id FROM `user` WHERE id = :id FOR UPDATE")
                .param("id", userId).query(Long.class).single();
    }

    /**
     * 잔액을 먼저 옮기고 원장을 적는다.
     *
     * <p>순서가 반대면 원장 INSERT가 외래 키 검사로 회원 행에 공유 잠금을 걸고, 같은 회원의 두 요청이
     * 그 잠금을 쥔 채 서로의 UPDATE를 기다린다.
     *
     * <p>같은 근거가 두 번 오면 {@code ux_point_transaction_source}가 INSERT를 거절하고 호출자의
     * 트랜잭션이 통째로 되돌아간다.
     */
    private void move(Long userId, int delta, String reason, Long refId) {
        if (delta == 0) {
            // 원장은 0을 담지 않는다(ERD §3.27). 총액이 10원 미만인 취소의 페널티가 0원이다.
            return;
        }
        int moved = jdbcClient.sql("""
                        UPDATE `user` SET point_balance = point_balance + :delta, updated_at = UTC_TIMESTAMP(6)
                        WHERE id = :id AND point_balance + :delta >= 0
                        """)
                .param("id", userId).param("delta", delta).update();
        if (moved == 0) {
            throw insufficient(userId);
        }
        jdbcClient.sql("""
                        INSERT INTO point_transaction (user_id, amount, reason, ref_id, created_at)
                        VALUES (:id, :delta, :reason, :refId, UTC_TIMESTAMP(6))
                        """)
                .param("id", userId).param("delta", delta).param("reason", reason).param("refId", refId)
                .update();
    }

    private ApiException insufficient(Long userId) {
        int balance = jdbcClient.sql("SELECT point_balance FROM `user` WHERE id = :id FOR UPDATE")
                .param("id", userId).query(Integer.class).single();
        return ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "POINTS_INSUFFICIENT",
                "사용할 수 있는 포인트를 초과했습니다. 최대 " + balance + "P까지 사용할 수 있습니다.");
    }

    private static int requireNotNegative(int amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("포인트는 양수로 넘긴다. 부호는 사유가 정한다: " + amount);
        }
        return amount;
    }
}
