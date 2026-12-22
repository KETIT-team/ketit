package com.getit.offer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.error.ApiException;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.ListingUnavailableEvent;
import com.getit.contract.PriceOfferService;
import com.getit.matching.ListingMatchingService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** AC-OFFER-OFFER-001~013·AC-OFFER-RESV-001~007을 실제 MySQL로 검증한다. 매칭·결제는 경계 밖이라 모의한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class OfferApiTest {
    static final long SELLER = 59001, B = 59002, C = 59003, D = 59004;
    static final long NEGOTIABLE = 59001, FIXED = 59002, DUTCH = 59003, FACE_132000 = 59004, OTHER = 59005;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired JwtTokenService tokens;
    @Autowired ObjectMapper mapper;
    @Autowired PriceOfferService payable;
    @Autowired OfferReservationExpiryScheduler scheduler;
    @Autowired ApplicationEventPublisher events;
    @MockitoBean ListingMatchingService matching;
    @MockitoBean OfferEventPublisher publisher;

    @BeforeEach
    void fixtures() {
        for (long id : new long[] {SELLER, B, C, D}) {
            jdbc.sql("INSERT INTO `user`(id,email,password_hash,nickname,review_score,created_at,updated_at) VALUES(:id,:email,'x',:nick,4.20,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))")
                    .param("id", id).param("email", "offer" + id + "@example.test").param("nick", "사용자" + id).update();
        }
        jdbc.sql("INSERT INTO performance(id,kopis_id,title,venue_name,starts_on,ends_on,created_at,updated_at) VALUES(59001,'OFFER59','공연','공연장','2026-01-01','2099-12-31',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))").update();
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES(59001,59001,'2099-09-20 10:00:00',UTC_TIMESTAMP(6))").update();
        listing(NEGOTIABLE, "NORMAL", 100000, 100000, true);
        listing(FIXED, "NORMAL", 100000, 100000, false);
        listing(DUTCH, "DUTCH", null, 100000, false);
        jdbc.sql("INSERT INTO listing_dutch(listing_id,start_price,floor_price,step_amount,step_interval_sec,started_at) VALUES(:id,100000,60000,10000,600,UTC_TIMESTAMP(6))").param("id", DUTCH).update();
        listing(FACE_132000, "NORMAL", 132000, 132000, true);
        listing(OTHER, "NORMAL", 100000, 100000, true);
    }

    private void listing(long id, String type, Integer price, int face, boolean negotiable) {
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,seat_numbers,
                  seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                VALUES (:id,:seller,59001,:type,1,'RESERVED','VIP',1,'A','12','[8]',FALSE,'["PIN"]',:price,:face,:negotiable,
                  'AVAILABLE',0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                """).param("id", id).param("seller", SELLER).param("type", type).param("price", price, java.sql.Types.INTEGER)
                .param("face", face).param("negotiable", negotiable).update();
    }

    private String bearer(long user) { return "Bearer " + tokens.issueAccessToken(user, Role.USER); }

    private MockHttpServletRequestBuilder create(long buyer, long listingId, Object price) {
        return post("/api/price-offers").header("Authorization", bearer(buyer)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"listingId\":" + listingId + ",\"offeredPrice\":" + price + "}");
    }

    private long offer(long buyer, long listingId, int price) throws Exception {
        String body = mvc.perform(create(buyer, listingId, price)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING")).andExpect(jsonPath("$.expiresAt").isEmpty())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("priceOfferId").asLong();
    }

    private MockHttpServletRequestBuilder action(long user, long offerId, String action) {
        return post("/api/price-offers/" + offerId + "/" + action).header("Authorization", bearer(user));
    }

    private MockHttpServletRequestBuilder accept(long user, long offerId, int version) {
        return action(user, offerId, "accept").contentType(MediaType.APPLICATION_JSON).content("{\"listingVersion\":" + version + "}");
    }

    private String offerStatus(long offerId) {
        return jdbc.sql("SELECT status FROM price_offer WHERE id = :id").param("id", offerId).query(String.class).single();
    }

    private String listingStatus(long listingId) {
        return jdbc.sql("SELECT status FROM listing WHERE id = :id").param("id", listingId).query(String.class).single();
    }

    /** AC-OFFER-OFFER-002·003·004·005. */
    @Test
    void createValidatesSchemaListingAndPriceWithoutTouchingTheListing() throws Exception {
        mvc.perform(post("/api/price-offers").header("Authorization", bearer(B)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"listingId\":59001,\"offeredPrice\":50000,\"minOfferedPrice\":1000}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mvc.perform(create(SELLER, NEGOTIABLE, 50000)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_NOT_ALLOWED"));
        mvc.perform(create(B, FIXED, 50000)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_NOT_ALLOWED"));
        mvc.perform(create(B, DUTCH, 50000)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_NOT_ALLOWED"));
        jdbc.sql("UPDATE listing SET status = 'SOLD' WHERE id = :id").param("id", OTHER).update();
        mvc.perform(create(B, OTHER, 50000)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LISTING_NOT_AVAILABLE"));
        mvc.perform(create(B, 424242, 50000)).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("LISTING_NOT_FOUND"));
        mvc.perform(post("/api/price-offers").contentType(MediaType.APPLICATION_JSON).content("{\"listingId\":59001,\"offeredPrice\":50000}"))
                .andExpect(status().isUnauthorized());

        // 정가 100,000·공개가 60,000: 9,000(최소 미달·1,000 단위), 60,000(공개가 미만 아님), 35,500(단위)은 422, 30,000만 생성.
        jdbc.sql("UPDATE listing SET price = 60000 WHERE id = :id").param("id", NEGOTIABLE).update();
        mvc.perform(create(B, NEGOTIABLE, 9000)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[*].code").value(org.hamcrest.Matchers.contains("OFFER_BELOW_MINIMUM")));
        mvc.perform(create(B, NEGOTIABLE, 60000)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.fieldErrors[0].code").value("OFFER_NOT_BELOW_PUBLIC_PRICE"));
        mvc.perform(create(B, NEGOTIABLE, 35500)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.fieldErrors[0].code").value("OFFER_NOT_MULTIPLE_OF_1000"));
        mvc.perform(create(B, NEGOTIABLE, "\"abc\"")).andExpect(status().isUnprocessableContent());
        offer(B, NEGOTIABLE, 30000);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_offer WHERE listing_id = :id").param("id", NEGOTIABLE).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT price, version, status FROM listing WHERE id = :id").param("id", NEGOTIABLE)
                .query((rs, n) -> rs.getInt(1) + "/" + rs.getInt(2) + "/" + rs.getString(3)).single()).isEqualTo("60000/0/AVAILABLE");

        // 정가 132,000: 최소 제안 단가는 14,000이다(OFFER-OFFER-005).
        mvc.perform(create(B, FACE_132000, 13000)).andExpect(status().isUnprocessableContent());
        offer(B, FACE_132000, 14000);
        verify(matching, never()).matchForListing(anyLong());
    }

    /** AC-OFFER-OFFER-006·007. */
    @Test
    void limitsThreeOffersPerListingAndOnePendingAtATime() throws Exception {
        long first = offer(B, NEGOTIABLE, 50000);
        // created_at·updated_at은 UTC 벽시계로 저장된다. JVM 시간대(KST)로 저장되면 9시간 뒤가 된다.
        assertThat(jdbc.sql("SELECT ABS(TIMESTAMPDIFF(SECOND, created_at, UTC_TIMESTAMP(6))) FROM price_offer WHERE id = :id").param("id", first)
                .query(Long.class).single()).isLessThan(5);
        mvc.perform(create(B, NEGOTIABLE, 55000)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_ALREADY_PENDING"));
        mvc.perform(action(B, first, "withdraw")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WITHDRAWN"))
                .andExpect(jsonPath("$.remainingOfferCount").value(2));
        long second = offer(B, NEGOTIABLE, 55000);
        mvc.perform(action(SELLER, second, "reject")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        long third = offer(B, NEGOTIABLE, 56000);
        jdbc.sql("UPDATE price_offer SET status = 'EXPIRED' WHERE id = :id").param("id", third).update();

        mvc.perform(create(B, NEGOTIABLE, 57000)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_LIMIT_EXCEEDED"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_offer WHERE listing_id = :id AND buyer_id = :b").param("id", NEGOTIABLE).param("b", B)
                .query(Integer.class).single()).isEqualTo(3);
        offer(C, NEGOTIABLE, 50000);
    }

    /** GET /api/price-offers — 역할·소유·정렬·커서. */
    @Test
    void listsBySellerOrBuyerScopeSortedByPriceDescending() throws Exception {
        long b = offer(B, NEGOTIABLE, 50000);
        long c = offer(C, NEGOTIABLE, 60000);
        long d = offer(D, NEGOTIABLE, 50000);
        offer(B, OTHER, 40000);

        mvc.perform(get("/api/price-offers").header("Authorization", bearer(SELLER))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/price-offers").header("Authorization", bearer(SELLER)).param("role", "OWNER")).andExpect(status().isUnprocessableContent());
        mvc.perform(get("/api/price-offers").header("Authorization", bearer(SELLER)).param("role", "SELLER").param("status", "OPEN")).andExpect(status().isUnprocessableContent());
        mvc.perform(get("/api/price-offers").header("Authorization", bearer(SELLER)).param("role", "SELLER").param("limit", "101")).andExpect(status().isUnprocessableContent());
        mvc.perform(get("/api/price-offers").header("Authorization", bearer(SELLER)).param("role", "SELLER").param("page", "1")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/price-offers").header("Authorization", bearer(B)).param("role", "SELLER").param("listingId", String.valueOf(NEGOTIABLE)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("LISTING_ACCESS_FORBIDDEN"));

        String page = mvc.perform(get("/api/price-offers").header("Authorization", bearer(SELLER)).param("role", "SELLER")
                        .param("listingId", String.valueOf(NEGOTIABLE)).param("status", "PENDING").param("limit", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].priceOfferId").value(c)).andExpect(jsonPath("$.items[1].priceOfferId").value(b))
                .andExpect(jsonPath("$.items[0].buyerNickname").value("사용자" + C)).andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();
        String cursor = mapper.readTree(page).get("nextCursor").asString();
        mvc.perform(get("/api/price-offers").header("Authorization", bearer(SELLER)).param("role", "SELLER")
                        .param("listingId", String.valueOf(NEGOTIABLE)).param("status", "PENDING").param("limit", "2").param("cursor", cursor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.items[0].priceOfferId").value(d))
                .andExpect(jsonPath("$.hasNext").value(false)).andExpect(jsonPath("$.nextCursor").isEmpty());
        mvc.perform(get("/api/price-offers").header("Authorization", bearer(B)).param("role", "BUYER"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(2)));
        mvc.perform(get("/api/price-offers").header("Authorization", bearer(B)).param("role", "BUYER").param("cursor", cursor)).andExpect(status().isBadRequest());
    }

    /** AC-OFFER-OFFER-001·009·010·011, AC-OFFER-RESV-001·002. */
    @Test
    void acceptReservesTheListingRejectsTheRestAndBlocksASecondAcceptance() throws Exception {
        long b = offer(B, NEGOTIABLE, 80000);
        long c = offer(C, NEGOTIABLE, 70000);
        long d = offer(D, NEGOTIABLE, 60000);

        mvc.perform(accept(B, b, 0)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PRICE_OFFER_ACCESS_FORBIDDEN"));
        mvc.perform(action(C, b, "reject")).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PRICE_OFFER_ACCESS_FORBIDDEN"));
        mvc.perform(accept(SELLER, b, 3)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        mvc.perform(action(SELLER, b, "accept").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(action(SELLER, b, "accept").contentType(MediaType.APPLICATION_JSON).content("{\"listingVersion\":-1}")).andExpect(status().isUnprocessableContent());
        mvc.perform(action(SELLER, b, "counter")).andExpect(status().isNotFound());
        assertThat(offerStatus(b)).isEqualTo("PENDING");

        mvc.perform(accept(SELLER, b, 0)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED")).andExpect(jsonPath("$.listingStatus").value("RESERVED"))
                .andExpect(jsonPath("$.buyerId").value(B)).andExpect(jsonPath("$.offeredPrice").value(80000))
                .andExpect(jsonPath("$.rejectedPriceOfferIds", hasSize(2))).andExpect(jsonPath("$.listingVersion").value(1))
                .andExpect(jsonPath("$.expiresAt").isString()).andExpect(jsonPath("$.reservedUntil").isString());
        assertThat(offerStatus(b)).isEqualTo("ACCEPTED");
        assertThat(offerStatus(c)).isEqualTo("REJECTED");
        assertThat(offerStatus(d)).isEqualTo("REJECTED");
        var reserved = jdbc.sql("SELECT status, reserved_buyer_id, reserved_until, price, version FROM listing WHERE id = :id").param("id", NEGOTIABLE)
                .query((rs, n) -> rs.getString(1) + "/" + rs.getLong(2) + "/" + (rs.getObject(3) != null) + "/" + rs.getInt(4) + "/" + rs.getInt(5)).single();
        assertThat(reserved).isEqualTo("RESERVED/" + B + "/true/100000/1");
        Instant expires = jdbc.sql("SELECT expires_at FROM price_offer WHERE id = :id").param("id", b).query(LocalDateTime.class).single().toInstant(ZoneOffset.UTC);
        Instant until = jdbc.sql("SELECT reserved_until FROM listing WHERE id = :id").param("id", NEGOTIABLE).query(LocalDateTime.class).single().toInstant(ZoneOffset.UTC);
        assertThat(expires).isEqualTo(until);
        assertThat(Duration.between(Instant.now(), expires)).isBetween(Duration.ofMinutes(9), Duration.ofMinutes(10).plusSeconds(5));
        verify(matching, never()).matchForListing(anyLong());
        verify(publisher).afterCommit(org.mockito.ArgumentMatchers.eq(NEGOTIABLE), org.mockito.ArgumentMatchers.eq(b),
                org.mockito.ArgumentMatchers.eq("ACCEPTED"), org.mockito.ArgumentMatchers.eq(80000),
                org.mockito.ArgumentMatchers.eq(OfferStatus.ACCEPTED), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());

        // 두 번째 수락은 매물이 이미 RESERVED라 409, C의 제안도 이미 REJECTED라 전이 불가.
        mvc.perform(accept(SELLER, c, 1)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PRICE_OFFER_NOT_TRANSITIONABLE"));
        long late = offer(D, OTHER, 50000);
        jdbc.sql("UPDATE price_offer SET listing_id = :l WHERE id = :id").param("l", NEGOTIABLE).param("id", late).update();
        mvc.perform(accept(SELLER, late, 1)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LISTING_NOT_AVAILABLE"));

        // ACCEPTED 철회는 409이고 예약은 그대로다. 종결 상태의 재전이도 전부 409다.
        mvc.perform(action(B, b, "withdraw")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PRICE_OFFER_NOT_TRANSITIONABLE"));
        mvc.perform(action(SELLER, b, "reject")).andExpect(status().isConflict());
        mvc.perform(action(SELLER, c, "reject")).andExpect(status().isConflict());
        mvc.perform(action(C, c, "withdraw")).andExpect(status().isConflict());
        mvc.perform(action(C, b, "withdraw")).andExpect(status().isForbidden());
        mvc.perform(action(SELLER, 424242, "reject")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PRICE_OFFER_NOT_FOUND"));
        assertThat(listingStatus(NEGOTIABLE)).isEqualTo("RESERVED");
    }

    /** AC-OFFER-RESV-006과 BE-2 접점: 예약 구매자만 결제하고 성공하면 PAID다. */
    @Test
    void onlyTheReservedBuyerMayPayAndPaymentMarksPaid() throws Exception {
        long b = offer(B, NEGOTIABLE, 80000);
        assertThatThrownBy(() -> payable.requirePayable(b, B)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("PRICE_OFFER_NOT_PAYABLE"));
        mvc.perform(accept(SELLER, b, 0)).andExpect(status().isOk());

        assertThatThrownBy(() -> payable.requirePayable(b, C)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("FORBIDDEN"));
        assertThatThrownBy(() -> payable.requirePayable(424242L, B)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("PRICE_OFFER_NOT_FOUND"));
        PriceOfferService.PayableOffer offer = payable.requirePayable(b, B);
        assertThat(offer).isEqualTo(new PriceOfferService.PayableOffer(b, NEGOTIABLE, B, 80000));

        jdbc.sql("UPDATE price_offer SET expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND) WHERE id = :id").param("id", b).update();
        assertThatThrownBy(() -> payable.requirePayable(b, B)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("RESERVATION_EXPIRED"));

        // 대사로 늦게 확정된 결제도 PAID다. 창이 지났어도 markPaid는 막지 않는다(OFFER-RESV-007).
        payable.markPaid(b);
        assertThat(offerStatus(b)).isEqualTo("PAID");
        assertThatThrownBy(() -> payable.markPaid(b)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.code()).isEqualTo("PRICE_OFFER_NOT_TRANSITIONABLE"));
    }

    /** AC-OFFER-RESV-003·004·007(전반): 만료는 예약을 풀고 매칭을 한 번 재실행하며 PAYMENT_PENDING은 건드리지 않는다. */
    @Test
    void expiryReleasesTheReservationAndRematchesOnlyWhenAvailableAgain() throws Exception {
        long b = offer(B, NEGOTIABLE, 80000);
        mvc.perform(accept(SELLER, b, 0)).andExpect(status().isOk());
        Instant now = Instant.now();

        scheduler.tick(now);
        assertThat(offerStatus(b)).isEqualTo("ACCEPTED");
        assertThat(listingStatus(NEGOTIABLE)).isEqualTo("RESERVED");
        verify(matching, never()).matchForListing(anyLong());

        Instant later = now.plus(Duration.ofMinutes(11));
        jdbc.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id").param("id", NEGOTIABLE).update();
        scheduler.tick(later);
        assertThat(offerStatus(b)).isEqualTo("ACCEPTED");
        verify(matching, never()).matchForListing(anyLong());

        jdbc.sql("UPDATE listing SET status = 'RESERVED' WHERE id = :id").param("id", NEGOTIABLE).update();
        scheduler.tick(later);
        assertThat(offerStatus(b)).isEqualTo("EXPIRED");
        var released = jdbc.sql("SELECT status, reserved_buyer_id, reserved_until, version FROM listing WHERE id = :id").param("id", NEGOTIABLE)
                .query((rs, n) -> rs.getString(1) + "/" + rs.getObject(2) + "/" + rs.getObject(3) + "/" + rs.getInt(4)).single();
        assertThat(released).isEqualTo("AVAILABLE/null/null/2");
        verify(matching).matchForListing(NEGOTIABLE);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_offer WHERE listing_id = :id AND buyer_id = :b").param("id", NEGOTIABLE).param("b", B)
                .query(Integer.class).single()).isEqualTo(1);
        mvc.perform(create(B, NEGOTIABLE, 81000)).andExpect(status().isCreated());
    }

    /** 제재 중인 판매자의 매물은 SUSPENDED_BY_POLICY로 복귀하고 매칭은 재실행되지 않는다(LIST-STATE-007). */
    @Test
    void expiryHonoursTheSellerGuard() throws Exception {
        long b = offer(B, NEGOTIABLE, 80000);
        mvc.perform(accept(SELLER, b, 0)).andExpect(status().isOk());
        jdbc.sql("UPDATE `user` SET seller_status = 'TEMPORARILY_SUSPENDED' WHERE id = :id").param("id", SELLER).update();

        scheduler.tick(Instant.now().plus(Duration.ofMinutes(11)));

        assertThat(offerStatus(b)).isEqualTo("EXPIRED");
        assertThat(listingStatus(NEGOTIABLE)).isEqualTo("SUSPENDED_BY_POLICY");
        verify(matching, never()).matchForListing(anyLong());
    }

    /** AC-OFFER-RESV-007(후반): 결제 실패로 매물이 AVAILABLE로 돌아간 뒤 남은 ACCEPTED는 다음 틱이 EXPIRED로 정리한다. */
    @Test
    void orphanedAcceptedOffersExpireAfterTheListingLeftTheReservation() throws Exception {
        long b = offer(B, NEGOTIABLE, 80000);
        mvc.perform(accept(SELLER, b, 0)).andExpect(status().isOk());
        jdbc.sql("UPDATE listing SET status = 'AVAILABLE', reserved_buyer_id = NULL, reserved_until = NULL WHERE id = :id").param("id", NEGOTIABLE).update();

        // 예약 시각(10분)이 남았어도 기다리지 않는다. 결제가 실패로 확정된 순간 끝난 제안이다.
        scheduler.tick(Instant.now());
        assertThat(offerStatus(b)).isEqualTo("EXPIRED");
        verify(matching, never()).matchForListing(anyLong());
    }

    /** AC-OFFER-OFFER-013: 수락 외 경로로 매물이 AVAILABLE을 벗어나면 같은 트랜잭션에서 남은 PENDING이 거절된다. */
    @Test
    void listingLeavingAvailableRejectsItsPendingOffers() throws Exception {
        long b = offer(B, NEGOTIABLE, 80000);
        long bOther = offer(B, OTHER, 40000);
        long c = offer(C, NEGOTIABLE, 70000);

        jdbc.sql("UPDATE listing SET status = 'SOLD' WHERE id = :id").param("id", NEGOTIABLE).update();
        events.publishEvent(new ListingUnavailableEvent(NEGOTIABLE));

        assertThat(offerStatus(b)).isEqualTo("REJECTED");
        assertThat(offerStatus(c)).isEqualTo("REJECTED");
        assertThat(offerStatus(bOther)).isEqualTo("PENDING");
        mvc.perform(accept(SELLER, b, 0)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PRICE_OFFER_NOT_TRANSITIONABLE"));
    }

    /** AC-OFFER-OFFER-015: 수락은 지금 매물 조건으로 제안을 다시 검사한다 — 수정 이벤트를 놓친 경로의 방어선이다. */
    @Test
    void acceptRechecksTheListingTerms() throws Exception {
        long b = offer(B, NEGOTIABLE, 80000);
        long c = offer(C, OTHER, 70000);

        jdbc.sql("UPDATE listing SET negotiable = FALSE WHERE id = :id").param("id", NEGOTIABLE).update();
        mvc.perform(accept(SELLER, b, 0)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_NOT_ALLOWED"));
        assertThat(listingStatus(NEGOTIABLE)).isEqualTo("AVAILABLE");

        jdbc.sql("UPDATE listing SET price = 70000 WHERE id = :id").param("id", OTHER).update();
        mvc.perform(accept(SELLER, c, 0)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OFFER_NOT_ALLOWED"));
        assertThat(offerStatus(c)).isEqualTo("PENDING");
        assertThat(listingStatus(OTHER)).isEqualTo("AVAILABLE");
    }
}
