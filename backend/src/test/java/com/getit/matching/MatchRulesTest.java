package com.getit.matching;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.getit.agent.Agent;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * 상세 매칭 규칙의 단위 테스트. 정본은 {@code AP-MATCH-005}·{@code 006}·{@code 007}이다.
 *
 * <p>DB를 쓰지 않는다. 이 규칙들이 매칭 결과를 결정하므로 전 조합을 빠르게 돌릴 수 있어야 하고,
 * 그래서 {@link MatchRules}를 순수 함수로 만들어 두었다.
 */
class MatchRulesTest {

    private static final Instant NOW = Instant.parse("2026-09-02T00:00:00Z");

    @Nested
    @DisplayName("제한 없음의 비대칭")
    class Unrestricted {

        @Test
        @DisplayName("구매자의 빈 배열과 NULL은 제한 없음이다")
        void buyerBlanksAllowEverything() {
            assertThat(MatchRules.matches(agent().build(), listing().build(), NOW)).isTrue();
        }

        @Test
        @DisplayName("판매자 값이 없으면 제한 없음이 아니라 불일치다")
        void missingSellerDataMismatches() {
            Agent floorBound = agent().seatType("RESERVED").floors(1, 1).build();
            assertThat(MatchRules.matches(floorBound, listing().floor(null).build(), NOW)).isFalse();
            assertThat(MatchRules.matches(floorBound, listing().floor(1).build(), NOW)).isTrue();
        }

        @Test
        @DisplayName("후기 없는 판매자는 0점이 아니라 판정 불가다")
        void missingReviewScoreMismatches() {
            Agent picky = agent().minScore(new BigDecimal("4.00")).build();
            assertThat(MatchRules.matches(picky, listing().score(null).build(), NOW)).isFalse();
            assertThat(MatchRules.matches(picky, listing().score(new BigDecimal("3.90")).build(), NOW))
                    .isFalse();
            assertThat(MatchRules.matches(picky, listing().score(new BigDecimal("4.00")).build(), NOW))
                    .isTrue();
        }
    }

    @Test
    @DisplayName("매수가 정확히 같지 않으면 후보가 아니다 — 부분 구매는 없다")
    void quantityMustMatchExactly() {
        Agent wantsTwo = agent().quantity(2).build();
        assertThat(MatchRules.matches(wantsTwo, listing().quantity(3).build(), NOW)).isFalse();
        assertThat(MatchRules.matches(wantsTwo, listing().quantity(1).build(), NOW)).isFalse();
        assertThat(MatchRules.matches(wantsTwo, listing().quantity(2).build(), NOW)).isTrue();
    }

    @Test
    @DisplayName("앞번호 상한은 번호 하나라도 넘으면 불일치다 — 최솟값만 보지 않는다")
    void frontNumberChecksEveryNumber() {
        Agent bound = agent().seatType("RESERVED").maxFrontNumber(10).quantity(2).build();

        // 앞자리 1장 + 뒷자리 1장. 최솟값만 보면 통과해 버리는 바로 그 경우다.
        assertThat(MatchRules.matches(bound, listing().quantity(2).seatNumbers(List.of(3, 40)).build(), NOW))
                .isFalse();
        assertThat(MatchRules.matches(bound, listing().quantity(2).seatNumbers(List.of(3, 7)).build(), NOW))
                .isTrue();
        // 비교할 번호가 아예 없으면 판정 불가 = 불일치.
        assertThat(MatchRules.matches(bound, listing().quantity(2).seatNumbers(List.of()).build(), NOW))
                .isFalse();
    }

    @Test
    @DisplayName("앞번호 하한도 번호 전부에 적용한다 — 한 장이라도 앞이면 불일치다")
    void frontNumberLowerBoundChecksEveryNumber() {
        Agent bound = agent().seatType("RESERVED").minFrontNumber(10).quantity(2).build();

        assertThat(MatchRules.matches(bound, listing().quantity(2).seatNumbers(List.of(3, 40)).build(), NOW))
                .isFalse();
        assertThat(MatchRules.matches(bound, listing().quantity(2).seatNumbers(List.of(10, 40)).build(), NOW))
                .isTrue();
    }

    @Test
    @DisplayName("하한과 상한을 같이 걸면 범위 안의 매물만 통과한다")
    void frontNumberRangeNeedsBothEnds() {
        Agent range = agent().seatType("RESERVED").minFrontNumber(10).maxFrontNumber(20).quantity(2).build();

        assertThat(MatchRules.matches(range, listing().quantity(2).seatNumbers(List.of(12, 14)).build(), NOW))
                .isTrue();
        assertThat(MatchRules.matches(range, listing().quantity(2).seatNumbers(List.of(9, 14)).build(), NOW))
                .isFalse();
        assertThat(MatchRules.matches(range, listing().quantity(2).seatNumbers(List.of(12, 21)).build(), NOW))
                .isFalse();
    }

    @Test
    @DisplayName("구역 조건은 정확히 일치할 때만 통과하고, 구역이 없는 매물은 불일치다")
    void zoneNeedsExactMatch() {
        Agent wantsZone = agent().zones(List.of("A구역")).build();

        assertThat(MatchRules.matches(wantsZone, listing().zone("A구역").build(), NOW)).isTrue();
        // 부분 일치로 넓히면 자동결제가 다른 자리를 사 버린다(AP-MATCH-005).
        assertThat(MatchRules.matches(wantsZone, listing().zone("A블록").build(), NOW)).isFalse();
        assertThat(MatchRules.matches(wantsZone, listing().zone("A").build(), NOW)).isFalse();
        // 구역은 판매자 선택 입력이라 비어 있을 수 있다. 판정 불가 = 불일치(AP-MATCH-006).
        assertThat(MatchRules.matches(wantsZone, listing().zone(null).build(), NOW)).isFalse();
        // 조건이 비어 있으면 구역 없는 매물도 통과한다.
        assertThat(MatchRules.matches(agent().build(), listing().zone(null).build(), NOW)).isTrue();
    }

    @Test
    @DisplayName("열 범위는 숫자로 적힌 열에만 걸리고, 비숫자 열은 조건을 건 순간 불일치다")
    void rowRangeOnlyMatchesNumericRows() {
        Agent range = agent().seatType("RESERVED").rowRange(5, 10).build();

        assertThat(MatchRules.matches(range, listing().rowNoNum(7).build(), NOW)).isTrue();
        assertThat(MatchRules.matches(range, listing().rowNoNum(4).build(), NOW)).isFalse();
        assertThat(MatchRules.matches(range, listing().rowNoNum(11).build(), NOW)).isFalse();
        // `가`열·`A`열은 row_no_num이 NULL이다. 대소를 매길 수 없으니 판정 불가 = 불일치.
        assertThat(MatchRules.matches(range, listing().rowNoNum(null).build(), NOW)).isFalse();
        // 조건을 걸지 않으면 비숫자 열 매물도 그대로 후보다.
        assertThat(MatchRules.matches(agent().build(), listing().rowNoNum(null).build(), NOW)).isTrue();
    }

    /**
     * 층은 2026-09-23에 복수 선택에서 범위가 됐다. 후보 목록에 매이지 않으므로 그 공연에 지금
     * 없는 층도 걸 수 있고, 그때는 아무것도 안 잡힐 뿐이다({@code AP-REG-009}).
     */
    @Test
    @DisplayName("층 범위는 범위 안의 층만 통과하고, 층이 없는 매물은 조건을 건 순간 불일치다")
    void floorRangeMatchesInclusiveBounds() {
        Agent range = agent().seatType("RESERVED").floors(1, 3).build();

        assertThat(MatchRules.matches(range, listing().floor(1).build(), NOW)).isTrue();
        assertThat(MatchRules.matches(range, listing().floor(3).build(), NOW)).isTrue();
        assertThat(MatchRules.matches(range, listing().floor(4).build(), NOW)).isFalse();
        // 스탠딩은 floor가 NULL이다. 판정 불가 = 불일치(AP-MATCH-006).
        assertThat(MatchRules.matches(range, listing().floor(null).build(), NOW)).isFalse();
        // 조건을 걸지 않으면 층 없는 매물도 그대로 후보다.
        assertThat(MatchRules.matches(agent().build(), listing().floor(null).build(), NOW)).isTrue();
    }

    @Test
    @DisplayName("열은 한쪽만 걸어도 된다")
    void rowRangeAcceptsOneEnd() {
        assertThat(MatchRules.matches(agent().seatType("RESERVED").rowRange(5, null).build(),
                listing().rowNoNum(100).build(), NOW)).isTrue();
        assertThat(MatchRules.matches(agent().seatType("RESERVED").rowRange(null, 5).build(),
                listing().rowNoNum(100).build(), NOW)).isFalse();
    }

    @Test
    @DisplayName("스탠딩의 앞번호는 좌석번호가 아니라 입장번호와 비교한다")
    void standingComparesEntryNumbers() {
        Agent bound = agent().seatType("STANDING").maxFrontNumber(50).build();
        assertThat(MatchRules.matches(bound,
                listing().seatType("STANDING").entryNumbers(List.of(20)).build(), NOW)).isTrue();
        assertThat(MatchRules.matches(bound,
                listing().seatType("STANDING").entryNumbers(List.of(200)).build(), NOW)).isFalse();
    }

    @Test
    @DisplayName("연석은 판매자 표기만 본다. 좌석번호 연속성은 요구하지 않는다")
    void adjacencyUsesSellerAttestationOnly() {
        Agent adjacent = agent().seatType("RESERVED").quantity(2).adjacentOnly(true).build();

        // 번호가 3, 5로 떨어져 있어도 판매자가 연석이라고 표기했으면 후보다.
        assertThat(MatchRules.matches(adjacent,
                listing().quantity(2).seatNumbers(List.of(3, 5)).adjacent(true).build(), NOW)).isTrue();
        // 번호가 붙어 있어도 표기가 없으면 후보가 아니다.
        assertThat(MatchRules.matches(adjacent,
                listing().quantity(2).seatNumbers(List.of(3, 4)).adjacent(false).build(), NOW)).isFalse();
    }

    @Test
    @DisplayName("거래방식은 교집합이 하나라도 있으면 통과한다")
    void deliveryIntersects() {
        Agent wants = agent().delivery(List.of("PIN", "SHIPPING")).build();
        assertThat(MatchRules.matches(wants, listing().delivery(List.of("ONSITE", "SHIPPING")).build(), NOW))
                .isTrue();
        assertThat(MatchRules.matches(wants, listing().delivery(List.of("ONSITE", "OTHER")).build(), NOW))
                .isFalse();
    }

    @Test
    @DisplayName("거래방식은 PIN → ONSITE → SHIPPING → OTHER 순서로 하나 고른다")
    void deliveryPreferenceOrder() {
        Agent any = agent().build();
        assertThat(MatchRules.chooseDeliveryMethod(any,
                listing().delivery(List.of("OTHER", "SHIPPING", "PIN")).build())).isEqualTo("PIN");
        assertThat(MatchRules.chooseDeliveryMethod(any,
                listing().delivery(List.of("OTHER", "SHIPPING")).build())).isEqualTo("SHIPPING");

        // 구매자가 고른 것 안에서만 정한다.
        Agent onlyOther = agent().delivery(List.of("OTHER")).build();
        assertThat(MatchRules.chooseDeliveryMethod(onlyOther,
                listing().delivery(List.of("PIN", "OTHER")).build())).isEqualTo("OTHER");
    }

    @Test
    @DisplayName("배송이면 3000원, 아니면 0원이다")
    void shippingFee() {
        assertThat(MatchRules.shippingFeeFor("SHIPPING")).isEqualTo(3_000);
        assertThat(MatchRules.shippingFeeFor("PIN")).isZero();
        assertThat(MatchRules.shippingFeeFor("ONSITE")).isZero();
        assertThat(MatchRules.shippingFeeFor("OTHER")).isZero();
    }

    @Test
    @DisplayName("교집합이 비었는데 거래방식을 고르려 하면 규칙이 갈라진 것이므로 터진다")
    void emptyIntersectionIsABug() {
        Agent onlyPin = agent().delivery(List.of("PIN")).build();
        assertThatThrownBy(() -> MatchRules.chooseDeliveryMethod(
                onlyPin, listing().delivery(List.of("ONSITE")).build()))
                .isInstanceOf(IllegalStateException.class);
    }

    @Nested
    @DisplayName("더치 단가")
    class Dutch {

        private final ListingRow.DutchParams params =
                new ListingRow.DutchParams(100_000, 70_000, 10_000, 600, NOW);

        @Test
        @DisplayName("경과 시간만큼 틱이 지나 내려가고 하한가 아래로는 안 간다")
        void ticksDownToFloor() {
            assertThat(DutchPricer.unitPriceAt(params, NOW)).isEqualTo(100_000);
            assertThat(DutchPricer.unitPriceAt(params, NOW.plus(9, ChronoUnit.MINUTES))).isEqualTo(100_000);
            assertThat(DutchPricer.unitPriceAt(params, NOW.plus(10, ChronoUnit.MINUTES))).isEqualTo(90_000);
            assertThat(DutchPricer.unitPriceAt(params, NOW.plus(35, ChronoUnit.MINUTES))).isEqualTo(70_000);
            // 하한가에 닿은 뒤로는 더 내려가지 않는다.
            assertThat(DutchPricer.unitPriceAt(params, NOW.plus(10, ChronoUnit.HOURS))).isEqualTo(70_000);
        }

        @Test
        @DisplayName("간격은 초 단위다 — 시연용 1초 간격은 초마다 한 칸씩 내려간다")
        void oneSecondIntervalDropsEverySecond() {
            ListingRow.DutchParams demo = new ListingRow.DutchParams(100_000, 70_000, 10_000, 1, NOW);

            assertThat(DutchPricer.unitPriceAt(demo, NOW.plusMillis(999))).isEqualTo(100_000);
            assertThat(DutchPricer.unitPriceAt(demo, NOW.plusSeconds(1))).isEqualTo(90_000);
            assertThat(DutchPricer.unitPriceAt(demo, NOW.plusSeconds(2))).isEqualTo(80_000);
            assertThat(DutchPricer.unitPriceAt(demo, NOW.plusSeconds(60))).isEqualTo(70_000);
        }

        @Test
        @DisplayName("등록 시점엔 상한을 넘던 매물이 하락 후에는 후보가 된다")
        void becomesAffordableOverTime() {
            Agent agent = agent().maxUnitPrice(85_000).build();
            ListingRow dutchListing = listing().price(null).dutch(params).build();

            assertThat(MatchRules.matches(agent, dutchListing, NOW)).isFalse();
            assertThat(MatchRules.matches(agent, dutchListing, NOW.plus(20, ChronoUnit.MINUTES))).isTrue();
        }
    }

    // ---- 픽스처 ----------------------------------------------------------

    private static AgentBuilder agent() {
        return new AgentBuilder();
    }

    private static ListingBuilder listing() {
        return new ListingBuilder();
    }

    /** 조건을 전부 비운 에이전트에서 시작해 필요한 것만 좁힌다. */
    private static final class AgentBuilder {
        private Long sessionId;
        private int maxUnitPrice = 120_000;
        private int quantity = 1;
        private String seatType;
        private List<String> seatGrades = List.of();
        private Integer minFloor;
        private Integer maxFloor;
        private List<String> zones = List.of();
        private Integer minRowNo;
        private Integer maxRowNo;
        private Integer minFrontNumber;
        private Integer maxFrontNumber;
        private boolean adjacentOnly;
        private List<String> delivery = List.of();
        private BigDecimal minScore;

        AgentBuilder maxUnitPrice(int value) {
            this.maxUnitPrice = value;
            return this;
        }

        AgentBuilder quantity(int value) {
            this.quantity = value;
            return this;
        }

        AgentBuilder seatType(String value) {
            this.seatType = value;
            return this;
        }

        AgentBuilder floors(int min, int max) {
            this.minFloor = min;
            this.maxFloor = max;
            return this;
        }

        AgentBuilder zones(List<String> value) {
            this.zones = value;
            return this;
        }

        AgentBuilder rowRange(Integer from, Integer to) {
            this.minRowNo = from;
            this.maxRowNo = to;
            return this;
        }

        AgentBuilder minFrontNumber(Integer value) {
            this.minFrontNumber = value;
            return this;
        }

        AgentBuilder maxFrontNumber(Integer value) {
            this.maxFrontNumber = value;
            return this;
        }

        AgentBuilder adjacentOnly(boolean value) {
            this.adjacentOnly = value;
            return this;
        }

        AgentBuilder delivery(List<String> value) {
            this.delivery = value;
            return this;
        }

        AgentBuilder minScore(BigDecimal value) {
            this.minScore = value;
            return this;
        }

        Agent build() {
            return Agent.register(1L, 10L, 100L, sessionId, maxUnitPrice, quantity, seatType,
                    seatGrades, minFloor, maxFloor, zones, minRowNo, maxRowNo, minFrontNumber, maxFrontNumber, adjacentOnly, delivery, minScore,
                    NOW.plus(3, ChronoUnit.HOURS));
        }
    }

    /** 조건을 전부 갖춘 매물에서 시작해 필요한 것만 비운다. */
    private static final class ListingBuilder {
        private int quantity = 1;
        private String seatType = "RESERVED";
        private Integer floor = 1;
        private String zone = "A구역";
        private Integer rowNoNum = 12;
        private List<Integer> entryNumbers = List.of();
        private List<Integer> seatNumbers = List.of(5);
        private boolean adjacent;
        private List<String> delivery = List.of("PIN", "ONSITE", "SHIPPING", "OTHER");
        private Integer price = 100_000;
        private BigDecimal score = new BigDecimal("4.50");
        private ListingRow.DutchParams dutch;

        ListingBuilder quantity(int value) {
            this.quantity = value;
            return this;
        }

        ListingBuilder seatType(String value) {
            this.seatType = value;
            return this;
        }

        ListingBuilder floor(Integer value) {
            this.floor = value;
            return this;
        }

        ListingBuilder rowNoNum(Integer value) {
            this.rowNoNum = value;
            return this;
        }

        ListingBuilder zone(String value) {
            this.zone = value;
            return this;
        }

        ListingBuilder entryNumbers(List<Integer> value) {
            this.entryNumbers = value;
            return this;
        }

        ListingBuilder seatNumbers(List<Integer> value) {
            this.seatNumbers = value;
            return this;
        }

        ListingBuilder adjacent(boolean value) {
            this.adjacent = value;
            return this;
        }

        ListingBuilder delivery(List<String> value) {
            this.delivery = value;
            return this;
        }

        ListingBuilder price(Integer value) {
            this.price = value;
            return this;
        }

        ListingBuilder score(BigDecimal value) {
            this.score = value;
            return this;
        }

        ListingBuilder dutch(ListingRow.DutchParams value) {
            this.dutch = value;
            return this;
        }

        ListingRow build() {
            return new ListingRow(500L, 20L, 100L, dutch == null ? "FIXED" : "DUTCH", quantity,
                    seatType, "VIP", floor, zone, rowNoNum, entryNumbers, seatNumbers, adjacent, delivery,
                    price, NOW, score, dutch, "AVAILABLE");
        }
    }
}
