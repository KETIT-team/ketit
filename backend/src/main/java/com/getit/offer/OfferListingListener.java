package com.getit.offer;

import com.getit.contract.ListingTermsChangedEvent;
import com.getit.contract.ListingUnavailableEvent;
import java.time.Instant;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * OFFER-OFFER-013 — 제안 수락이 아닌 경로로 매물이 {@code AVAILABLE}을 벗어나면 남은 {@code PENDING}을
 * <b>같은 트랜잭션에서</b> 거절한다. 발행자의 스레드에서 동기로 실행되므로 발행 트랜잭션에 합류한다.
 * 발행 지점은 매물 숨김·영구 삭제·회차 경과 비활성(BE-3)과 수동구매·에이전트 선점(BE-2)이다.
 */
@Component
class OfferListingListener {
    private final OfferService offers;

    OfferListingListener(OfferService offers) { this.offers = offers; }

    @EventListener
    public void on(ListingUnavailableEvent event) {
        offers.rejectPendingForListing(event.listingId(), Instant.now());
    }

    /** OFFER-OFFER-015 — 매물 수정으로 받을 수 없게 된 {@code PENDING}만 거절한다. */
    @EventListener
    public void on(ListingTermsChangedEvent event) {
        offers.rejectPendingThatNoLongerFit(event.listingId(), Instant.now());
    }
}
