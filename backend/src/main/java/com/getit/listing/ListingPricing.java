package com.getit.listing;

import java.time.Duration;
import java.time.Instant;

/**
 * 매물 응답의 가격 파생값. 정본은 listing-api.md §2.3과 {@code LIST-DUTCH-001}·{@code LIST-PRICE-005}다.
 *
 * <pre>
 * currentUnitPrice = max(floor_price,
 *                        start_price - step_amount × ⌊elapsed_seconds / interval_seconds⌋)
 * discountRate     = ⌊(face_value - currentUnitPrice) × 100 / face_value⌋
 * </pre>
 *
 * <p><b>두 값 모두 응답 조립 시점의 계산이며 저장 컬럼이 아니다.</b> 매물 조회는 {@code listing}·
 * {@code listing_dutch}에 어떤 UPDATE도 발생시키지 않고 가격 변동 이력 테이블도 없다 —
 * 시작가·하락폭·간격·시작시각 네 값이 곧 이력이다({@code LIST-DUTCH-002}).
 *
 * <p>매칭 시각의 단가는 여기가 아니라 {@code com.getit.matching.DutchPricer}가 계산한다. 두
 * 곳으로 나뉜 이유는 소유가 다르기 때문이다 — 저쪽은 체결 금액을 정하고 이쪽은 화면에 보일
 * 값을 만든다. 수식은 같고 §2.3이 그 하나의 정본이다.
 */
public final class ListingPricing {

    private ListingPricing() {
    }

    /** 더치면 계산값, 일반이면 {@code listing.price} 그대로다. */
    public static int currentUnitPrice(Listing listing, ListingDutch dutch, Instant now) {
        if (!listing.isDutch() || dutch == null) {
            return listing.getPrice();
        }
        return unitPriceAt(dutch, now);
    }

    public static int unitPriceAt(ListingDutch dutch, Instant now) {
        if (dutch.getIntervalSeconds() <= 0 || dutch.getStepAmount() <= 0) {
            return Math.max(dutch.getStartPrice(), dutch.getFloorPrice());
        }
        long elapsedSeconds = Duration.between(dutch.getStartedAt(), now).toSeconds();
        if (elapsedSeconds <= 0) {
            return dutch.getStartPrice();
        }
        long ticks = elapsedSeconds / dutch.getIntervalSeconds();
        long price = dutch.getStartPrice() - ticks * dutch.getStepAmount();
        return (int) Math.max(price, dutch.getFloorPrice());
    }

    /**
     * 할인율. 정수 퍼센트로 <b>버림</b>한다.
     *
     * <p>132,000 → 105,000의 실제 비율은 20.45%지만 20으로 표기한다. 반올림하면 표시 할인율이
     * 실제 할인율을 넘어 구매자가 받는 혜택을 과장하게 된다(§2.3).
     */
    public static int discountRate(int faceValue, int currentUnitPrice) {
        if (faceValue <= 0) {
            return 0;
        }
        long discounted = (long) (faceValue - currentUnitPrice) * 100 / faceValue;
        return (int) Math.max(discounted, 0);
    }

    /**
     * 다음 하락 시각. 현재가가 이미 하한이면 {@code null}이다.
     *
     * <p>기산시각이 아직 오지 않았으면 첫 하락은 {@code started_at + 간격}이다 — 기산시각
     * 자체는 하락이 아니라 시작이다.
     */
    public static Instant nextDropAt(ListingDutch dutch, Instant now) {
        if (dutch == null || atFloor(dutch, now)) {
            return null;
        }
        long elapsedSeconds = Duration.between(dutch.getStartedAt(), now).toSeconds();
        long ticks = elapsedSeconds <= 0 ? 0 : elapsedSeconds / dutch.getIntervalSeconds();
        return dutch.getStartedAt().plus(Duration.ofSeconds((ticks + 1) * dutch.getIntervalSeconds()));
    }

    /** 다음 하락 이후의 단가. 현재가가 이미 하한이면 {@code null}이다. */
    public static Integer nextUnitPrice(ListingDutch dutch, Instant now) {
        Instant next = nextDropAt(dutch, now);
        return next == null ? null : unitPriceAt(dutch, next);
    }

    private static boolean atFloor(ListingDutch dutch, Instant now) {
        return unitPriceAt(dutch, now) <= dutch.getFloorPrice();
    }
}
