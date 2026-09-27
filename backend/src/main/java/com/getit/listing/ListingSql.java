package com.getit.listing;

/**
 * 매물 조회 SQL 조각. 여러 도메인이 같은 판정을 써야 하는 것만 여기 둔다.
 *
 * <p>구매 가능 판정이 한 곳에 있어야 하는 이유는 {@code PERF-LAST-005}와
 * {@code PERF-BROWSE-003}이 같은 말로 적고 있다 — 술어를 복사하면 같은 공연을 두고
 * 화면마다 다른 건수가 나오고, 어느 쪽이 맞는지 화면만 보고 알 수 없다.
 */
public final class ListingSql {

    /**
     * 구매 가능한 매물. 매물 테이블 별칭이 {@code l}이라고 전제한다.
     *
     * <p>소프트 삭제를 함께 보는 이유는 {@code deleted_at}이 있는 행의
     * {@code status}가 그대로 남기 때문이다 — 상태만 보면 지워진 매물이 건수에 들어온다.
     */
    public static final String AVAILABLE = "l.status = 'AVAILABLE' AND l.deleted_at IS NULL";

    /**
     * 조회 시각의 유효단가. {@code NORMAL}은 {@code l.price}, {@code DUTCH}는 {@code LIST-DUTCH-001}
     * 계산식이다(정본은 {@code listing-api.md} §2.3, 자바 쪽은 {@link ListingPricing#unitPriceAt}).
     * 별칭 {@code l}·{@code d}({@code LEFT JOIN listing_dutch d})와 {@code :now} 바인딩을 전제한다.
     */
    public static final String UNIT_PRICE = """
            CASE WHEN l.type = 'NORMAL' THEN l.price ELSE
              CASE WHEN COALESCE(d.step_interval_sec, d.step_interval_min * 60) <= 0 OR d.step_amount <= 0
                THEN GREATEST(d.start_price, d.floor_price)
                WHEN :now <= d.started_at THEN d.start_price
                ELSE GREATEST(d.floor_price, d.start_price - d.step_amount *
                  FLOOR(TIMESTAMPDIFF(MICROSECOND, d.started_at, :now)
                    / (CAST(COALESCE(d.step_interval_sec, d.step_interval_min * 60) AS DECIMAL(20,0)) * 1000000))) END
            END
            """;

    /**
     * 조회 시각의 할인율(정수 %, 버림). {@link ListingPricing#discountRate}와 같은 식이며
     * {@link #UNIT_PRICE}와 같은 전제를 둔다.
     */
    public static final String DISCOUNT_RATE = "CASE WHEN l.face_value <= 0 THEN 0 ELSE GREATEST(0, FLOOR(("
            + "l.face_value - (" + UNIT_PRICE + ")) * 100 / l.face_value)) END";

    private ListingSql() {
    }
}
