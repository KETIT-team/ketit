package com.getit.listing;

import static org.assertj.core.api.Assertions.assertThat;

import com.getit.matching.DutchPricer;
import com.getit.matching.ListingRow;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class DutchSecondIntervalTest {
    @Test
    void displayAndPurchaseAgreeAtSecondBoundariesAndFloor() {
        Instant start = Instant.parse("2026-09-27T00:00:00Z");
        ListingDutch listing = ListingDutch.of(1L, 100000, 60000, 10000, 1, start, 1);
        ListingRow.DutchParams matching = new ListingRow.DutchParams(100000, 60000, 10000, 1, start, 1);
        long[] milliseconds = {-1, 0, 999, 1000, 1999, 2000, 4000, 60000};
        int[] prices = {100000, 100000, 100000, 90000, 90000, 80000, 60000, 60000};
        for (int i = 0; i < milliseconds.length; i++) {
            Instant now = start.plusMillis(milliseconds[i]);
            assertThat(ListingPricing.unitPriceAt(listing, now)).isEqualTo(prices[i]);
            assertThat(DutchPricer.unitPriceAt(matching, now)).isEqualTo(prices[i]);
        }
        assertThat(ListingPricing.nextDropAt(listing, start.plusMillis(999))).isEqualTo(start.plusSeconds(1));
        assertThat(ListingPricing.nextDropAt(listing, start.plusSeconds(1))).isEqualTo(start.plusSeconds(2));
        assertThat(ListingPricing.nextDropAt(listing, start.plusSeconds(4))).isNull();
    }

    @Test
    void legacyMinuteIntervalStillDropsAtSixtySeconds() {
        Instant start = Instant.parse("2026-09-27T00:00:00Z");
        ListingDutch listing = ListingDutch.of(1L, 100000, 60000, 10000, 1, start);
        assertThat(ListingPricing.unitPriceAt(listing, start.plusSeconds(59))).isEqualTo(100000);
        assertThat(ListingPricing.unitPriceAt(listing, start.plusSeconds(60))).isEqualTo(90000);
    }
}
