package com.getit.offer;

import com.getit.matching.ListingMatchingService;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 10분 예약 만료 스케줄러. 정본은 offer-chat-api.md §6.2와 OFFER-RESV-003·004다.
 *
 * <p>{@code ix_listing_reservation}으로 {@code RESERVED AND reserved_until <= now}를 스캔하고 매물마다
 * {@link OfferExpiryService#expire}를 자기 트랜잭션으로 돈다. 매물이 {@code AVAILABLE}로 복귀한 경우에만
 * 커밋 뒤 기존 공개가격으로 매칭을 재실행한다 — 제안 단가는 매칭 비교에 쓰이지 않는다.
 * 스캔 대상이 {@code RESERVED}뿐이므로 결제로 {@code PAYMENT_PENDING}이 된 건은 잡히지 않는다(OFFER-RESV-007).
 */
@Component
@ConditionalOnProperty(name = "getit.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class OfferReservationExpiryScheduler {
    private static final Logger log = LoggerFactory.getLogger(OfferReservationExpiryScheduler.class);
    private static final int BATCH = 100;

    private final OfferRepository offers;
    private final OfferExpiryService expiry;
    private final ListingMatchingService matching;

    public OfferReservationExpiryScheduler(OfferRepository offers, OfferExpiryService expiry, ListingMatchingService matching) {
        this.offers = offers;
        this.expiry = expiry;
        this.matching = matching;
    }

    @Scheduled(fixedDelayString = "${getit.scheduling.offer-expiry-interval:PT30S}")
    public void tick() { tick(Instant.now()); }

    void tick(Instant now) {
        for (Long listingId : offers.expiredReservations(now, BATCH)) {
            try {
                if (expiry.expire(listingId, now)) {
                    matching.matchForListing(listingId);
                }
            } catch (RuntimeException e) {
                // 한 건이 터져도 나머지를 계속한다. 다음 주기에 다시 집힌다.
                log.warn("예약 만료 처리에 실패했다. listing={}", listingId, e);
            }
        }
        for (Long priceOfferId : offers.orphanedAcceptedOffers(BATCH)) {
            try {
                expiry.expireOrphan(priceOfferId, now);
            } catch (RuntimeException e) {
                log.warn("남은 ACCEPTED 제안 만료에 실패했다. priceOffer={}", priceOfferId, e);
            }
        }
    }
}
