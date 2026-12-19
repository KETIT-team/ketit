package com.getit.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.hamcrest.Matchers.containsString;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** AC-LIST-HOME-001: 홈 최신 매물 피드의 적격 선별·정렬을 실제 MySQL로 검증한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class RecentListingApiTest {

    private static final long SELLER = 10201;
    private static final long FUTURE_SESSION = 10201;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired JwtTokenService tokens;

    Instant now;
    long nextListingId;

    @BeforeEach
    void fixtures() {
        now = Instant.now();
        nextListingId = 10211;
        jdbc.sql("INSERT INTO `user`(id,email,password_hash,nickname,review_score,created_at,updated_at) VALUES (:id,'recent1@example.test','x','최신1',NULL,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))")
                .param("id", SELLER).update();
        jdbc.sql("INSERT INTO performance(id,kopis_id,title,venue_name,poster_url,starts_on,ends_on,created_at,updated_at) VALUES (:id,'RECENT10201','최신 공연','공연장','http://posters.example.test/10201.jpg','2026-01-01','2099-12-31',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))")
                .param("id", FUTURE_SESSION).update();
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (:id,:id,'2099-09-12 10:00:00',UTC_TIMESTAMP(6))")
                .param("id", FUTURE_SESSION).update();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    /** 일반(NORMAL) 매물을 {@code createdAt}에 등록한 것으로 심는다. */
    private long normalListing(Instant createdAt) {
        return normalListing(createdAt, FUTURE_SESSION, "AVAILABLE");
    }

    /** 회차·상태를 지정할 수 있는 일반(NORMAL) 매물 삽입. */
    private long normalListing(Instant createdAt, long sessionId, String status) {
        long id = nextListingId++;
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,seat_numbers,
                  seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                VALUES (:id,:seller,:session,'NORMAL',1,'RESERVED','R',1,'A','3','[7]',FALSE,'["PIN"]',50000,132000,TRUE,
                  :status,0,:createdAt,:createdAt)
                """).param("id", id).param("seller", SELLER).param("session", sessionId)
                .param("status", status).param("createdAt", utc(createdAt)).update();
        return id;
    }

    /** 이미 시작한 회차 하나를 심고 그 id를 돌려준다 — {@code FUTURE_SESSION}과 같은 공연 소속. */
    private long pastSession() {
        long id = nextListingId++;
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (:id,:performance,:startsAt,UTC_TIMESTAMP(6))")
                .param("id", id).param("performance", FUTURE_SESSION)
                .param("startsAt", utc(now.minus(Duration.ofHours(1)))).update();
        return id;
    }

    /** 더치(DUTCH) 매물을 {@code createdAt}에 등록한 것으로 심는다. 옥션은 {@code startedAt}에 시작한다(미래면 아직 시작 전). */
    private long dutchListing(Instant createdAt, Instant startedAt) {
        long id = nextListingId++;
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,seat_numbers,
                  seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                VALUES (:id,:seller,:session,'DUTCH',2,'RESERVED','R',1,'A','3','[5,6]',TRUE,'["PIN"]',NULL,132000,FALSE,
                  'AVAILABLE',0,:createdAt,:createdAt)
                """).param("id", id).param("seller", SELLER).param("session", FUTURE_SESSION)
                .param("createdAt", utc(createdAt)).update();
        jdbc.sql("INSERT INTO listing_dutch(listing_id,start_price,floor_price,step_amount,step_interval_sec,started_at) VALUES (:id,100000,60000,10000,600,:at)")
                .param("id", id).param("at", utc(startedAt)).update();
        return id;
    }

    @Test
    void returnsListingsNewestFirst() throws Exception {
        long older = normalListing(now.minus(Duration.ofHours(2)));
        long newer = normalListing(now.minus(Duration.ofMinutes(5)));

        mvc.perform(get("/api/home/recent-listings"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.items[0].listingId").value(newer))
                .andExpect(jsonPath("$.items[1].listingId").value(older))
                .andExpect(jsonPath("$.pricedAt").isNotEmpty());
    }

    @Test
    void authenticatedViewerDoesNotSeeOwnListings() throws Exception {
        long own = normalListing(now.minus(Duration.ofMinutes(1)));
        long other = normalListing(now.minus(Duration.ofMinutes(2)));
        jdbc.sql("INSERT INTO `user`(id,email,password_hash,nickname,review_score,created_at,updated_at) VALUES (10202,'recent2@example.test','x','최신2',NULL,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))").update();
        jdbc.sql("UPDATE listing SET seller_id = 10202 WHERE id = :id").param("id", other).update();

        mvc.perform(get("/api/home/recent-listings")
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(SELLER, Role.USER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(other));
        assertThat(own).isNotEqualTo(other);
    }

    @Test
    void excludesADutchListingWhoseAuctionHasNotStartedYet() throws Exception {
        // 방금 등록됐지만 옥션 시작은 미래다 — 등록 역순이면 맨 앞에 올 자리지만 제외돼야 한다.
        dutchListing(now, now.plus(Duration.ofHours(1)));
        long normal = normalListing(now.minus(Duration.ofHours(1)));

        mvc.perform(get("/api/home/recent-listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(normal));
    }

    @Test
    void includesAStartedDutchListingAlongsideNormalOnes() throws Exception {
        long dutch = dutchListing(now.minus(Duration.ofMinutes(1)), now.minus(Duration.ofMinutes(25)));
        long normal = normalListing(now.minus(Duration.ofHours(1)));

        mvc.perform(get("/api/home/recent-listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].listingId").value(dutch))
                .andExpect(jsonPath("$.items[0].dutch.floorPrice").value(60000))
                .andExpect(jsonPath("$.items[1].listingId").value(normal))
                .andExpect(jsonPath("$.items[1].dutch").doesNotExist());
    }

    @Test
    void limitIsOneToOneHundredOrElse422() throws Exception {
        // 상한이 12에서 100으로 올랐다(LIST-HOME-002) — 전체보기가 커서로 끝까지 받는다.
        mvc.perform(get("/api/home/recent-listings").param("limit", "100"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/home/recent-listings").param("limit", "0"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/home/recent-listings").param("limit", "101"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/home/recent-listings").param("limit", "abc"))
                .andExpect(status().isUnprocessableEntity());
    }

    /** AC-LIST-HOME-002: 커서로 넘긴 페이지가 겹치지도 빠뜨리지도 않고, 마지막 페이지에서 멈춘다. */
    @Test
    void pagesThroughWithACursorWithoutRepeatingOrSkipping() throws Exception {
        long oldest = normalListing(now.minus(Duration.ofHours(3)));
        long middle = normalListing(now.minus(Duration.ofHours(2)));
        long newest = normalListing(now.minus(Duration.ofMinutes(5)));

        JsonNode first = mapper.readTree(mvc.perform(get("/api/home/recent-listings").param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].listingId").value(newest))
                .andExpect(jsonPath("$.items[1].listingId").value(middle))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString());
        String cursor = first.get("nextCursor").asString();
        assertThat(cursor).isNotBlank();

        mvc.perform(get("/api/home/recent-listings").param("limit", "2").param("cursor", cursor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(oldest))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
    }

    /** 해석할 수 없는 커서는 400이다 — 서버가 발급하지 않은 형식이라 값 문제(422)가 아니다. */
    @Test
    void anUnreadableCursorIs400() throws Exception {
        mvc.perform(get("/api/home/recent-listings").param("cursor", "not-a-cursor"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void unknownParamsAndDuplicateKeysAre400() throws Exception {
        mvc.perform(get("/api/home/recent-listings").param("sort", "RECENT"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/home/recent-listings").param("limit", "1").param("limit", "2"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void excludesAHiddenListing() throws Exception {
        long hidden = normalListing(now.minus(Duration.ofMinutes(1)));
        jdbc.sql("UPDATE listing SET deleted_at = :now WHERE id = :id")
                .param("now", utc(now)).param("id", hidden).update();
        long visible = normalListing(now.minus(Duration.ofHours(1)));

        mvc.perform(get("/api/home/recent-listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(visible));
    }

    @Test
    void excludesAPermanentlyDeletedListing() throws Exception {
        long deleted = normalListing(now.minus(Duration.ofMinutes(1)));
        jdbc.sql("UPDATE listing SET permanently_deleted_at = :now WHERE id = :id")
                .param("now", utc(now)).param("id", deleted).update();
        long visible = normalListing(now.minus(Duration.ofHours(1)));

        mvc.perform(get("/api/home/recent-listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(visible));
    }

    @Test
    void excludesAListingWhoseSessionHasAlreadyStarted() throws Exception {
        // 방금 등록됐지만 회차가 이미 시작했다 — 등록 역순이면 맨 앞에 올 자리지만 제외돼야 한다.
        normalListing(now.minus(Duration.ofMinutes(1)), pastSession(), "AVAILABLE");
        long visible = normalListing(now.minus(Duration.ofHours(1)));

        mvc.perform(get("/api/home/recent-listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(visible));
    }

    @Test
    void excludesAListingThatIsNotAvailable() throws Exception {
        long sold = normalListing(now.minus(Duration.ofMinutes(1)), FUTURE_SESSION, "SOLD");
        long visible = normalListing(now.minus(Duration.ofHours(1)));

        mvc.perform(get("/api/home/recent-listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(visible));
    }
}
