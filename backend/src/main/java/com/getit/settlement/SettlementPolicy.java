package com.getit.settlement;

import java.time.Duration;
import java.util.Set;

/**
 * 정산 실행의 상수. 정본은 trade-api.md §6.2와 {@code AP-ORDER-004}·{@code AP-ORDER-008}이다.
 *
 * <p>이 영역에는 사용자 대면 오류가 없다 — 엔드포인트가 없기 때문이다(order-api.md §6.2).
 * 실패는 예외가 아니라 {@code settlement.status}로 드러나고 관리자 대사로 넘어간다.
 */
public final class SettlementPolicy {

    /**
     * 플랫폼측 원인 실패의 자동 재시도 상한.
     *
     * <p>연속 5회 실패로 한도에 닿으면 {@code REVIEW_REQUIRED}로 올린다. 무한 재시도를 두지
     * 않기 위한 상한이다({@code AP-ORDER-008}).
     */
    public static final int MAX_RETRIES = 5;

    /**
     * 플랫폼측 실패 뒤 첫 재시도까지의 간격. 시도마다 두 배다(5·10·20·40분).
     *
     * <p>잔액 부족·한도 초과는 사람이 계좌를 채우거나 날이 바뀌어야 풀린다. 1분 주기로 바로 다시
     * 보내면 5회가 5분 만에 끝나 아무것도 바뀌지 않은 채 관리자 확인으로 넘어간다.
     */
    public static final Duration RETRY_BACKOFF_BASE = Duration.ofMinutes(5);

    /**
     * 판매자가 고쳐야 하는 실패 — 받는 계좌번호 오류다. 복구 서비스가 시간으로 다시 보내지 않고
     * 판매자가 다른 계좌를 인증하면 다시 보낸다(AP-ORDER-004 "상대 계좌측 원인").
     */
    public static final Set<String> SELLER_FIXABLE_CODES = Set.of("A1003");

    private SettlementPolicy() {
    }

    public static boolean isSellerFixable(String failureCode) {
        return failureCode != null && SELLER_FIXABLE_CODES.contains(failureCode);
    }

    /** {@code attempts}번 보낸 뒤 다음 재시도까지 기다릴 시간. */
    public static Duration retryBackoff(long attempts) {
        long exponent = Math.max(0, Math.min(attempts, MAX_RETRIES) - 1);
        return RETRY_BACKOFF_BASE.multipliedBy(1L << exponent);
    }
}
