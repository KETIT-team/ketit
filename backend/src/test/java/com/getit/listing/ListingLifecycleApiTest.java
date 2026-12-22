package com.getit.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.ListingStateService;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest @AutoConfigureMockMvc @Import(TestcontainersConfiguration.class) @Transactional
class ListingLifecycleApiTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired JwtTokenService tokens;
    @Autowired ObjectMapper mapper;
    @Autowired ListingStateService states;
    String seller,other;

    @BeforeEach void fixtures() {
        seller="Bearer "+tokens.issueAccessToken(53501L,Role.USER);
        other="Bearer "+tokens.issueAccessToken(53502L,Role.USER);
        jdbc.sql("INSERT INTO `user`(id,email,password_hash,nickname,created_at,updated_at) VALUES(53501,'lifecycle1@example.test','x','판매자',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),(53502,'lifecycle2@example.test','x','구매자',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))").update();
        jdbc.sql("INSERT INTO performance(id,kopis_id,title,venue_name,starts_on,ends_on,seat_grade_parsed,seat_grade_prices,created_at,updated_at) VALUES(53501,'LIFE53501','공연','공연장','2026-01-01','2099-12-31',FALSE,'{}',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))").update();
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES(53501,53501,'2099-09-20 10:00:00',UTC_TIMESTAMP(6))").update();
        jdbc.sql("INSERT INTO payment_method(user_id,billing_key,issuer_code,masked_number,alias,status,created_at,updated_at) VALUES(53501,'bk-life','41','100576******8098','카드','ACTIVE',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))").update();
        for(long id=53501;id<=53503;id++) jdbc.sql("INSERT INTO listing(id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,row_no,seat_numbers,delivery,price,face_value,created_at,updated_at) VALUES(:id,53501,53501,'NORMAL',1,'RESERVED','VIP',1,'A','[1]','[\"PIN\"]',10000,10000,'2026-09-01 00:00:00',UTC_TIMESTAMP(6))").param("id",id).update();
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder action(long id,String action,int version) {
        return post("/api/listings/"+id+"/"+action).header("Authorization",seller).contentType(MediaType.APPLICATION_JSON).content("{\"version\":"+version+"}");
    }

    @Test void hidePreservesStatusAndCanBeReactivated() throws Exception {
        mvc.perform(action(53501,"hide",0)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.deletedAt").isString()).andExpect(jsonPath("$.version").value(1));
        // deleted_at은 UTC 벽시계로 저장된다. JVM 시간대(KST)로 저장되면 9시간 뒤가 된다.
        assertThat(jdbc.sql("SELECT ABS(TIMESTAMPDIFF(SECOND, deleted_at, UTC_TIMESTAMP(6))) FROM listing WHERE id=53501").query(Long.class).single()).isLessThan(5);
        mvc.perform(get("/api/listings/53501")).andExpect(status().isNotFound());
        mvc.perform(action(53501,"hide",1)).andExpect(status().isConflict());
        mvc.perform(action(53501,"reactivate",1)).andExpect(status().isOk()).andExpect(jsonPath("$.deletedAt").isEmpty()).andExpect(jsonPath("$.version").value(2));
        mvc.perform(get("/api/listings/53501")).andExpect(status().isOk());
    }

    /** 숨긴 사이 카드를 모두 해지했으면 되살리지 않는다. 등록할 때와 같은 조건이다(LIST-REG-007·ESCROW-PT-001). */
    @Test void reactivationNeedsAnActiveCard() throws Exception {
        mvc.perform(action(53501,"hide",0)).andExpect(status().isOk());
        jdbc.sql("UPDATE payment_method SET status='REVOKED' WHERE user_id=53501").update();

        mvc.perform(action(53501,"reactivate",1)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_NOT_REGISTERED"));
    }

    /**
     * 내 매물 목록의 자동인하 조건. 판매자가 자기 매물이 어디까지 내려갔고 다음에 언제 얼마가
     * 되는지 알아야 하는데 현재가 하나만 실려 있었다({@code S15P21B105-225}).
     */
    @Test void ownedListingsCarryDutchTermsOnlyForDutchListings() throws Exception {
        jdbc.sql("UPDATE listing SET type='DUTCH', price=NULL, face_value=150000 WHERE id=53503").update();
        jdbc.sql("INSERT INTO listing_dutch(listing_id,start_price,floor_price,step_amount,step_interval_sec,started_at) "
                + "VALUES(53503,150000,100000,1000,600,DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 25 MINUTE))").update();

        var response = mvc.perform(get("/api/listings/mine").header("Authorization",seller).param("status","AVAILABLE"))
                .andExpect(status().isOk())
                // 2틱 지났으므로 150,000 - 2,000이고 다음 하락은 147,000이다.
                .andExpect(jsonPath("$.items[?(@.listingId == 53503)].currentUnitPrice").value(148000))
                .andExpect(jsonPath("$.items[?(@.listingId == 53503)].dutch.startPrice").value(150000))
                .andExpect(jsonPath("$.items[?(@.listingId == 53503)].dutch.floorPrice").value(100000))
                .andExpect(jsonPath("$.items[?(@.listingId == 53503)].dutch.nextUnitPrice").value(147000))
                .andExpect(jsonPath("$.items[?(@.listingId == 53503)].dutch.nextDropAt").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        // 일반 판매 매물에는 키 자체가 없다.
        assertThat(mapper.readTree(response).get("items")).allSatisfy(item ->
                assertThat(item.has("dutch")).isEqualTo("DUTCH".equals(item.get("type").asString())));
    }

    /** 최저가에 닿으면 다음 하락이 없다 — 화면은 카운트다운 대신 `최저가 도달`을 적는다. */
    @Test void dutchTermsDropNextValuesAtFloor() throws Exception {
        jdbc.sql("UPDATE listing SET type='DUTCH', price=NULL, face_value=150000 WHERE id=53503").update();
        jdbc.sql("INSERT INTO listing_dutch(listing_id,start_price,floor_price,step_amount,step_interval_sec,started_at) "
                + "VALUES(53503,150000,100000,1000,600,DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 600 MINUTE))").update();

        var response = mvc.perform(get("/api/listings/mine").header("Authorization",seller).param("status","AVAILABLE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.listingId == 53503)].currentUnitPrice").value(100000))
                .andReturn().getResponse().getContentAsString();
        // 필드는 실리되 값이 null이다 — 매물 상세와 같은 약속이다(listing-api.md §6.1).
        var dutch = mapper.readTree(response).get("items").valueStream()
                .filter(item -> item.get("listingId").asLong() == 53503L).findFirst().orElseThrow().get("dutch");
        assertThat(dutch.has("nextDropAt")).isTrue();
        assertThat(dutch.get("nextDropAt").isNull()).isTrue();
        assertThat(dutch.get("nextUnitPrice").isNull()).isTrue();
    }

    @Test void permanentDeletionKeepsRowAndCanNeverBeReactivated() throws Exception {
        mvc.perform(delete("/api/listings/53501").param("version","0").header("Authorization",seller)).andExpect(status().isNoContent());
        mvc.perform(get("/api/listings/mine").header("Authorization",seller)).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2));
        mvc.perform(action(53501,"reactivate",1)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LISTING_PERMANENTLY_DELETED"));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM listing WHERE id=53501 AND deleted_at IS NOT NULL AND permanently_deleted_at IS NOT NULL").query(Integer.class).single()).isEqualTo(1);
    }

    @Test void checksOwnershipVersionStateAndUnknownFields() throws Exception {
        mvc.perform(post("/api/listings/53501/hide").header("Authorization",other).contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/listings/53501/reactivate").header("Authorization",other).contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}")).andExpect(status().isForbidden());
        mvc.perform(delete("/api/listings/53501").header("Authorization",other).param("version","0")).andExpect(status().isForbidden());
        // 정의되지 않은 쿼리 파라미터는 본문 필드와 같은 규칙으로 400이다(§1.2 (a)).
        mvc.perform(action(53501,"hide",0).param("force","true")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mvc.perform(action(53501,"reactivate",0).param("cursor","x")).andExpect(status().isBadRequest());
        mvc.perform(action(53501,"hide",4)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        jdbc.sql("UPDATE listing SET status='SOLD' WHERE id=53501").update();
        mvc.perform(action(53501,"hide",0)).andExpect(status().isConflict());
        mvc.perform(post("/api/listings/53502/hide").header("Authorization",seller).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/listings/53502/hide").header("Authorization",seller).contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"status\":\"SOLD\"}")).andExpect(status().isBadRequest());
    }

    @Test void reactivationChecksSellerAndSessionWithoutChangingState() throws Exception {
        mvc.perform(action(53501,"hide",0)).andExpect(status().isOk());
        jdbc.sql("UPDATE `user` SET seller_status='TEMPORARILY_SUSPENDED', sell_suspended_until='2099-01-02 03:04:05' WHERE id=53501").update();
        mvc.perform(action(53501,"reactivate",1)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SELLER_SUSPENDED"))
                .andExpect(jsonPath("$.sellerStatus").value("TEMPORARILY_SUSPENDED"))
                .andExpect(jsonPath("$.sellSuspendedUntil").value("2099-01-02T12:04:05+09:00"));
        jdbc.sql("UPDATE `user` SET seller_status='ACTIVE' WHERE id=53501").update();
        jdbc.sql("UPDATE performance_session SET starts_at='2020-01-01 00:00:00' WHERE id=53501").update();
        mvc.perform(action(53501,"reactivate",1)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SESSION_ALREADY_STARTED"));
        assertThat(jdbc.sql("SELECT version FROM listing WHERE id=53501").query(Integer.class).single()).isEqualTo(1);
    }

    @Test void mineUsesStableCursorAndIncludesHiddenOnlyForOwner() throws Exception {
        mvc.perform(action(53502,"hide",0)).andExpect(status().isOk());
        String first=mvc.perform(get("/api/listings/mine").header("Authorization",seller).param("limit","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].listingId").value(53503)).andReturn().getResponse().getContentAsString();
        String cursor=mapper.readTree(first).get("nextCursor").asString();
        mvc.perform(get("/api/listings/mine").header("Authorization",seller).param("cursor",cursor).param("limit","1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].listingId").value(53502));
        mvc.perform(get("/api/listings/mine").header("Authorization",seller).param("deleted","true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(get("/api/listings/mine").header("Authorization",other)).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/listings/mine")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/listings/mine").header("Authorization",seller).param("limit","101")).andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/listings/mine").header("Authorization",seller).param("deleted","maybe")).andExpect(status().isUnprocessableEntity());
    }

    @Test void reservationReleaseUsesSellerGuard() {
        states.reserveForOffer(53501L,53502L,Instant.now().plusSeconds(600),0);
        jdbc.sql("UPDATE `user` SET seller_status='TEMPORARILY_SUSPENDED' WHERE id=53501").update();
        states.releaseReservation(53501L);
        assertThat(jdbc.sql("SELECT status FROM listing WHERE id=53501").query(String.class).single()).isEqualTo("SUSPENDED_BY_POLICY");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM listing WHERE id=53501 AND reserved_buyer_id IS NULL AND reserved_until IS NULL").query(Integer.class).single()).isEqualTo(1);
    }
}
