package com.getit.offer;

import com.getit.contract.ListingStateService;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 10분 예약 만료의 매물별 트랜잭션. 정본은 offer-chat-api.md §6.2와 OFFER-RESV-003·005다.
 *
 * <p>매물 행을 먼저 잠그고 조건을 다시 읽는다 — 제안가 결제가 같은 순간 잠금을 먼저 잡았으면 매물은
 * 이미 {@code PAYMENT_PENDING}이고 여기서는 아무것도 하지 않는다. 매물 상태 복귀는
 * {@link ListingStateService#releaseReservation}에 위임하며 판매자 제재 가드도 그 안에 있다.
 */
@Service
public class OfferExpiryService {
    private final OfferRepository offers;
    private final ListingStateService states;
    private final OfferEventPublisher events;

    OfferExpiryService(OfferRepository offers, ListingStateService states, OfferEventPublisher events) {
        this.offers = offers;
        this.states = states;
        this.events = events;
    }

    /** @return 매물이 {@code AVAILABLE}로 복귀했으면 true. 호출자는 그때만 매칭을 재실행한다(OFFER-RESV-004) */
    @Transactional
    public boolean expire(long listingId, Instant now) {
        var listing = offers.lockListing(listingId).orElse(null);
        if (listing == null || !"RESERVED".equals(listing.status())
                || listing.reservedUntil() == null || listing.reservedUntil().isAfter(now)) {
            return false;
        }
        for (OfferRepository.Row row : offers.byStatus(listingId, OfferStatus.ACCEPTED)) {
            expire(row, now);
        }
        states.releaseReservation(listingId);
        return "AVAILABLE".equals(offers.listingStatus(listingId));
    }

    /** 매물이 이미 예약을 벗어났는데 남아 있는 {@code ACCEPTED} 제안(OFFER-RESV-007의 실패 결말). */
    @Transactional
    public void expireOrphan(long priceOfferId, Instant now) {
        var listing = offers.lockListingForOffer(priceOfferId).orElse(null);
        // 스캔한 뒤 매물이 다시 팔리는 중이 됐을 수 있다. 잠근 상태로 한 번 더 본다.
        if (listing == null || "RESERVED".equals(listing.status()) || "PAYMENT_PENDING".equals(listing.status())) {
            return;
        }
        offers.find(priceOfferId).filter(row -> row.status() == OfferStatus.ACCEPTED).ifPresent(row -> expire(row, now));
    }

    /**
     * 판매 중으로 돌아온 매물에 남은 {@code ACCEPTED} 제안을 끝낸다. 호출자가 매물을 잠그고 {@code AVAILABLE}인
     * 것을 확인한 트랜잭션 안이다. 스캔을 기다리면 그 사이 새 제안이 수락돼 {@code ACCEPTED}가 둘이 된다.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void expireLeftovers(long listingId, Instant now) {
        offers.byStatus(listingId, OfferStatus.ACCEPTED).forEach(row -> expire(row, now));
    }

    private void expire(OfferRepository.Row row, Instant now) {
        if (offers.transition(row.id(), OfferStatus.ACCEPTED, OfferStatus.EXPIRED, row.expiresAt(), now) == 1) {
            events.afterCommit(row.listingId(), row.id(), "EXPIRED", row.price(), OfferStatus.EXPIRED, null, now);
        }
    }
}
