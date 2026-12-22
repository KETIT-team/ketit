package com.getit.listing;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.security.CurrentUserProvider;
import com.getit.common.time.Kst;
import com.getit.contract.ListingStateService;
import com.getit.contract.ListingUnavailableEvent;
import com.getit.matching.MatchClaimService;
import jakarta.persistence.EntityManager;
import java.time.OffsetDateTime;
import java.time.Instant;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ListingLifecycleService {
    private final ListingRepository listings;
    private final CurrentUserProvider user;
    private final JdbcClient jdbc;
    private final ListingStateService states;
    private final MatchClaimService matching;
    private final EntityManager em;
    private final ApplicationEventPublisher events;
    private final SellerEligibilityReader eligibility;

    public ListingLifecycleService(ListingRepository listings, CurrentUserProvider user, JdbcClient jdbc,
            ListingStateService states, MatchClaimService matching, EntityManager em, ApplicationEventPublisher events,
            SellerEligibilityReader eligibility) {
        this.eligibility=eligibility; this.listings=listings; this.user=user; this.jdbc=jdbc; this.states=states; this.matching=matching; this.em=em; this.events=events;
    }

    @Transactional
    public StateResponse hide(Long id, Integer version, boolean permanent) {
        Listing listing=owned(id);
        requireVersion(listing,version);
        if (!listing.isAvailable() || listing.getPermanentlyDeletedAt()!=null || (!permanent && listing.isHidden())) throw ListingErrors.listingNotAvailable();
        Instant now=Instant.now();
        String sql=permanent
                ? "UPDATE listing SET deleted_at=:now,permanently_deleted_at=:now,version=version+1,updated_at=:now WHERE id=:id"
                : "UPDATE listing SET deleted_at=:now,version=version+1,updated_at=:now WHERE id=:id";
        jdbc.sql(sql).param("now",com.getit.common.time.Utc.toDb(now)).param("id",id).update();
        events.publishEvent(new ListingUnavailableEvent(id));
        em.refresh(listing);
        return response(listing);
    }

    @Transactional
    public ListingService.Claimed reactivate(Long id,Integer version) {
        Listing listing=owned(id);
        if(version==null) throw missingVersion();
        states.reactivate(id,version);
        // 숨긴 동안에는 마지막 카드도 해지할 수 있다. 되살릴 때 다시 본다.
        eligibility.requireActivePaymentMethod(listing.getSellerId());
        var payment=matching.claimBestAgent(id,Instant.now());
        em.refresh(listing);
        return new ListingService.Claimed(id,payment);
    }

    @Transactional(readOnly=true)
    public StateResponse state(Long id) { return response(listings.findById(id).orElseThrow(ListingErrors::listingNotFound)); }

    private Listing owned(Long id) {
        var listing=listings.findForUpdate(id).orElseThrow(ListingErrors::listingNotFound);
        em.refresh(listing,jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        user.requireOwner(listing.getSellerId()); return listing;
    }
    private static void requireVersion(Listing listing,Integer version) {
        if(version==null) throw missingVersion();
        if(version!=listing.getVersion()) throw ApiException.of(ErrorCode.VERSION_CONFLICT);
    }
    private static ApiException missingVersion() { return ApiException.validation(List.of(new FieldErrorItem("version","REQUIRED","버전을 입력해 주세요."))); }
    private static StateResponse response(Listing listing) { return new StateResponse(listing.getId(),listing.getStatus(),Kst.at(listing.getDeletedAt()),listing.getVersion()); }
    public record StateResponse(Long listingId,String status,OffsetDateTime deletedAt,int version) { }
}
