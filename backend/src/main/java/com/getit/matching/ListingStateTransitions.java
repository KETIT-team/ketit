package com.getit.matching;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.time.Utc;
import com.getit.contract.ListingStateService;
import com.getit.contract.ListingUnavailableEvent;
import com.getit.contract.SellerSuspensions;
import java.time.Instant;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 매물 상태 쓰기를 거래 영역에 유지한다. 호출자의 매물 잠금 트랜잭션에 합류한다. */
@Service
public class ListingStateTransitions implements ListingStateService {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ListingStateTransitions.class);
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;
    public ListingStateTransitions(JdbcClient jdbc, ApplicationEventPublisher events) { this.jdbc = jdbc; this.events = events; }

    @Override @Transactional
    public void reserveForOffer(Long id, Long buyerId, Instant until, int version) {
        // 판매자 행을 따로 잠그지 않는다. 다만 아래 status UPDATE가 FK 검사로 판매자 행에 공유 잠금을 건다(lock() 설명).
        State state = lock(id, "l");
        if (state.version() != version) throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        if (!"AVAILABLE".equals(state.status()) || state.hidden() || !state.startsAt().isAfter(Instant.now())) throw conflict("LISTING_NOT_AVAILABLE");
        jdbc.sql("UPDATE listing SET status='RESERVED',reserved_buyer_id=:buyer,reserved_until=:until,version=version+1,updated_at=UTC_TIMESTAMP(6) WHERE id=:id")
                .param("buyer", buyerId).param("until", Utc.toDb(until)).param("id", id).update();
    }

    @Override @Transactional
    public void releaseReservation(Long id) {
        State state = lock(id, "l, u");
        if (!"RESERVED".equals(state.status())) {
            // 멱등이다. 만료 스케줄러와 제안가 결제가 같은 매물을 두고 경합하면 진 쪽이 여기로 온다(OFFER-RESV-005).
            log.debug("예약이 아닌 매물의 예약 해제 요청을 건너뛴다. listing={}, status={}", id, state.status());
            return;
        }
        jdbc.sql("UPDATE listing SET status=:status,reserved_buyer_id=NULL,reserved_until=NULL,version=version+1,updated_at=UTC_TIMESTAMP(6) WHERE id=:id")
                .param("status", "ACTIVE".equals(state.sellerStatus()) ? "AVAILABLE" : "SUSPENDED_BY_POLICY").param("id", id).update();
    }

    @Override @Transactional
    public void reactivate(Long id, int version) {
        State state = lock(id, "l, u");
        if (state.deleted()) throw conflict("LISTING_PERMANENTLY_DELETED");
        if (!"SUSPENDED_BY_POLICY".equals(state.status()) && !state.hidden()) throw conflict("LISTING_NOT_SUSPENDED");
        if (state.version() != version) throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        if (!state.startsAt().isAfter(Instant.now())) throw conflict("SESSION_ALREADY_STARTED");
        if (!"ACTIVE".equals(state.sellerStatus())) throw SellerSuspensions.rejected(state.sellerStatus(), state.sellSuspendedUntil());
        jdbc.sql("UPDATE listing SET status='AVAILABLE',deleted_at=NULL,version=version+1,updated_at=UTC_TIMESTAMP(6) WHERE id=:id")
                .param("id", id).update();
    }

    @Override @Transactional
    public void suspendOnSale(Long sellerId) {
        List<Long> ids = jdbc.sql("SELECT id FROM listing WHERE seller_id=:seller AND status='AVAILABLE' AND deleted_at IS NULL ORDER BY id FOR UPDATE")
                .param("seller", sellerId).query(Long.class).list();
        for (Long id : ids) {
            jdbc.sql("UPDATE listing SET status='SUSPENDED_BY_POLICY',version=version+1,updated_at=UTC_TIMESTAMP(6) WHERE id=:id").param("id", id).update();
            events.publishEvent(new ListingUnavailableEvent(id));
        }
    }

    /**
     * @param tables 잠글 테이블 별칭. 회차 행은 잠그지 않는다 — 같은 회차의 다른 매물까지 기다리게 된다
     *
     * <p><b>매물 → 판매자가 이 시스템의 실제 잠금 순서다.</b> {@code listing.status}를 바꾸는 UPDATE는 어디서든 판매자
     * {@code user} 행에 공유 잠금을 건다 — {@code fk_listing_seller}를 받치는 인덱스가 {@code ix_listing_seller(seller_id,
     * status)}라, status를 바꾸면 그 인덱스 항목이 다시 쓰이고 InnoDB가 FK를 다시 검사한다(2026-12-21
     * {@code SHOW ENGINE INNODB STATUS}로 확인: 제안가 결제의 {@code UPDATE listing SET status} 가 {@code user} PRIMARY에
     * {@code lock mode S}를 기다렸다). 매칭·구매·예약·만료가 모두 매물을 먼저 잠그므로 이 순서는 저절로 지켜진다.
     *
     * <p>예외는 판매 정지({@code SellerSuspensionService})다. 판매자 행을 먼저 잡고 {@link #suspendOnSale}로 매물을 잠근다 —
     * 정지가 커밋되기 전에 새 매물 등록({@code SellerEligibilityReader}의 공유 잠금)이 끼지 않게 하려는 의도라 뒤집지
     * 않는다(뒤집으면 등록과 교착한다). 그래서 판정과 같은 판매자 매물의 구매·만료·재활성화가 겹치면 InnoDB가 한쪽을
     * 교착으로 되돌린다. 양쪽 다 트랜잭션 안에 외부 호출이 없어 되돌려도 돈은 움직이지 않고, 진 쪽은 409를 받거나
     * 다음 주기에 다시 한다. 2026-12-20에 이것을 판매자 → 매물로 바꾸려다(여기서 판매자 행을 먼저 따로 잠근다) 호출자가
     * 이미 매물을 쥐고 들어와 효과가 없었고, 호출자까지 판매자부터 잡게 하면 예약 마감 시각에 늘 겹치는 만료와 제안가
     * 결제가 교착했다 — 드문 판정 경합을 흔한 마감 경합과 바꾸는 셈이라 두었다.
     */
    private State lock(Long id, String tables) {
        if (tables.contains("u")) {
            jdbc.sql("SELECT u.id FROM listing l JOIN `user` u ON u.id=l.seller_id WHERE l.id=:id FOR UPDATE OF u")
                    .param("id", id).query(Long.class).optional();
        }
        return jdbc.sql("SELECT l.status,l.version,l.deleted_at,l.permanently_deleted_at,u.seller_status,u.sell_suspended_until,s.starts_at FROM listing l JOIN `user` u ON u.id=l.seller_id JOIN performance_session s ON s.id=l.session_id WHERE l.id=:id FOR UPDATE OF " + tables)
                .param("id", id).query((rs,n) -> new State(rs.getString("status"),rs.getInt("version"),Utc.fromDb(rs,"deleted_at")!=null,
                        Utc.fromDb(rs,"permanently_deleted_at")!=null,rs.getString("seller_status"),Utc.fromDb(rs,"sell_suspended_until"),Utc.fromDb(rs,"starts_at")))
                .optional().orElseThrow(() -> ApiException.of(HttpStatus.NOT_FOUND, "LISTING_NOT_FOUND", "매물을 찾을 수 없습니다."));
    }
    private static ApiException conflict(String code) { return ApiException.of(HttpStatus.CONFLICT, code, "현재 상태에서 매물을 변경할 수 없습니다."); }
    private record State(String status,int version,boolean hidden,boolean deleted,String sellerStatus,Instant sellSuspendedUntil,Instant startsAt) { }
}
