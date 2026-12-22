package com.getit.offer;

import com.getit.contract.PriceOfferService;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * {@link PriceOfferService}의 구현. 제안가 결제(BE-2)가 제안을 건드리는 유일한 통로다.
 *
 * <p>얇은 위임만 한다. 규칙은 전부 {@link OfferService}에 있다. 이 빈이 들어오면
 * {@code ContractStubConfig}의 스텁은 {@code @ConditionalOnMissingBean}으로 물러난다.
 */
@Service
public class PriceOfferContract implements PriceOfferService {
    private final OfferService offers;

    PriceOfferContract(OfferService offers) { this.offers = offers; }

    @Override
    public PayableOffer requirePayable(Long priceOfferId, Long buyerId) {
        return offers.requirePayable(priceOfferId, buyerId);
    }

    @Override
    public Optional<Long> findAccepted(Long listingId, Long buyerId, int unitPrice) {
        return offers.findAccepted(listingId, buyerId, unitPrice);
    }

    @Override
    public void markPaid(Long priceOfferId) {
        offers.markPaid(priceOfferId);
    }
}
