package com.getit.matching;

import java.time.Duration;
import java.time.Instant;

/**
 * 더치 매물의 <b>매칭 시각</b> 단가를 계산한다({@code AP-MATCH-009}).
 *
 * <p>가격을 컬럼에 미리 써 두지 않고 매번 계산하는 것이 설계 결정이다 — {@code listing.price}는
 * 더치에서 {@code NULL}이고 수식(시작가·하락폭·간격·기산시각)이 곧 이력이다. 1분마다 값을
 * 갱신하는 배치를 두면 그 배치가 밀린 동안 사용자가 보는 가격과 서버가 승인하는 가격이 갈라진다.
 *
 * <p>계산한 값은 체결 순간 {@code payment.unit_price}로 <b>스냅샷</b>된다. 그 뒤 더 내려가도
 * 이미 확정된 결제 금액은 따라 내려가지 않는다.
 */
public final class DutchPricer {

    private DutchPricer() {
    }

    /**
     * @param now 매칭 시각. 테스트에서 고정할 수 있게 인자로 받는다
     * @return 하한가 아래로는 내려가지 않는 현재 단가
     */
    public static int unitPriceAt(ListingRow.DutchParams dutch, Instant now) {
        if (dutch.intervalSeconds() <= 0 || dutch.stepAmount() <= 0) {
            // 하락하지 않는 더치는 시작가 그대로다. 0으로 나누는 대신 여기서 끊는다.
            return Math.max(dutch.startPrice(), dutch.floorPrice());
        }
        long elapsedSeconds = Duration.between(dutch.startedAt(), now).toSeconds();
        if (elapsedSeconds <= 0) {
            return dutch.startPrice();
        }
        long ticks = elapsedSeconds / dutch.intervalSeconds();
        long price = dutch.startPrice() - ticks * dutch.stepAmount();
        return (int) Math.max(price, dutch.floorPrice());
    }

    /** 더치면 계산값, 아니면 고정가. 고정가 매물의 {@code price}는 {@code NOT NULL}이다. */
    public static int unitPriceOf(ListingRow listing, Instant now) {
        return listing.isDutch() ? unitPriceAt(listing.dutch(), now) : listing.price();
    }
}
