package com.getit.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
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

/** AC-LIST-DUTCH-008: 적격 선별·정렬·공통 pricedAt·가격 파생값을 실제 MySQL로 검증한다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class HomeDutchApiTest {
    static final long SELLER_48 = 10101, SELLER_NULL = 10102, SELLER_50 = 10103;
    static final long FUTURE_SESSION = 10101, PAST_SESSION = 10102;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired JwtTokenService tokens;
    @Autowired ObjectMapper mapper;

    Instant now;

    @Test
    void secondIntervalIsUsedBySqlAndResponsePricing() throws Exception {
        dutch(10111, SELLER_48, FUTURE_SESSION, "AVAILABLE", Duration.ofSeconds(10), null);
        jdbc.sql("UPDATE listing_dutch SET step_interval_sec = 1 WHERE listing_id = 10111").update();
        mvc.perform(get("/api/home/dutch-listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].currentUnitPrice").value(60000))
                .andExpect(jsonPath("$.items[0].dutch.nextDropAt").doesNotExist());
    }

    @BeforeEach
    void fixtures() {
        now = Instant.now();
        jdbc.sql("INSERT INTO `user`(id,email,password_hash,nickname,review_score,created_at,updated_at) VALUES (10101,'home1@example.test','x','평점4.8',4.80,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),(10102,'home2@example.test','x','평점없음',NULL,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),(10103,'home3@example.test','x','평점5.0',5.00,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))")
                .update();
        jdbc.sql("INSERT INTO performance(id,kopis_id,title,venue_name,poster_url,starts_on,ends_on,created_at,updated_at) VALUES (10101,'HOME10101','홈 공연','공연장','http://posters.example.test/10101.jpg','2026-01-01','2099-12-31',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))")
                .update();
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (10101,10101,'2099-09-12 10:00:00',UTC_TIMESTAMP(6)),(10102,10101,'2020-01-01 10:00:00',UTC_TIMESTAMP(6))")
                .update();
    }

    /** 시작가 100,000·최저가 60,000·10분마다 10,000 하락하는 더치. {@code startedAgo} 전에 시작했다. */
    private void dutch(long id, long seller, long session, String status, Duration startedAgo, Instant deletedAt) {
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,seat_numbers,
                  seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,deleted_at,created_at,updated_at)
                VALUES (:id,:seller,:session,'DUTCH',2,'RESERVED','R',1,'A','3','[5,6]',TRUE,'["PIN"]',NULL,132000,FALSE,
                  :status,0,:deletedAt,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                """).param("id", id).param("seller", seller).param("session", session).param("status", status)
                .param("deletedAt", deletedAt == null ? null : utc(deletedAt), java.sql.Types.TIMESTAMP).update();
        // DATETIME(6)은 UTC 벽시계로 저장된다. JPA(hibernate jdbc.time_zone=UTC)가 쓰는 것과 같은 표현으로 넣는다.
        jdbc.sql("INSERT INTO listing_dutch(listing_id,start_price,floor_price,step_amount,step_interval_min,started_at) VALUES (:id,100000,60000,10000,10,:at)")
                .param("id", id).param("at", utc(now.minus(startedAgo))).update();
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private void seedCatalogue() {
        dutch(10111, SELLER_48, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(25), null);          // 80,000 · 4.8
        dutch(10112, SELLER_NULL, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(25), null);        // 80,000 · NULL
        dutch(10113, SELLER_50, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(25), null);          // 80,000 · 5.0 — 같은 공연의 다른 매물
        dutch(10114, SELLER_48, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(200), null);         // 60,000 최저가 도달 — 포함
        dutch(10115, SELLER_48, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(-30), null);         // 시작 전 옥션 — 제외
        dutch(10116, SELLER_48, PAST_SESSION, "AVAILABLE", Duration.ofMinutes(25), null);            // 지난 회차 — 제외
        dutch(10117, SELLER_48, FUTURE_SESSION, "SOLD", Duration.ofMinutes(25), null);               // 팔림 — 제외
        dutch(10118, SELLER_48, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(25), now);           // 숨김 — 제외
        dutch(10119, SELLER_48, FUTURE_SESSION, "SUSPENDED_BY_POLICY", Duration.ofMinutes(25), null); // 정책 정지 — 제외
        dutch(10120, SELLER_48, FUTURE_SESSION, "RESERVED", Duration.ofMinutes(25), null);           // 예약 중 — 제외
        dutch(10121, SELLER_48, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(25), now);           // 영구 삭제 — 제외
        jdbc.sql("UPDATE listing SET permanently_deleted_at = UTC_TIMESTAMP(6) WHERE id = 10121").update();
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,seat_numbers,
                  seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                VALUES (10122,10101,10101,'NORMAL',1,'RESERVED','R',1,'A','3','[7]',FALSE,'["PIN"]',50000,132000,TRUE,
                  'AVAILABLE',0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                """).update();                                                                     // 일반 매물 — 제외
    }

    @Test
    void returnsSellableDutchListingsSortedWithOneServerClock() throws Exception {
        seedCatalogue();

        String body = mvc.perform(get("/api/home/dutch-listings").param("limit", "12"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items", hasSize(4)))
                // 내려가는 중 셋이 평점 순으로 먼저, 바닥에 닿은 10114가 맨 뒤다.
                .andExpect(jsonPath("$.items[0].listingId").value(10113))
                .andExpect(jsonPath("$.items[1].listingId").value(10111))
                .andExpect(jsonPath("$.items[2].listingId").value(10112))
                .andExpect(jsonPath("$.items[3].listingId").value(10114))
                .andExpect(jsonPath("$.pricedAt").isString())
                .andReturn().getResponse().getContentAsString();

        JsonNode page = mapper.readTree(body);
        OffsetDateTime pricedAt = OffsetDateTime.parse(page.get("pricedAt").asString());
        assertThat(pricedAt.getOffset().getTotalSeconds()).isEqualTo(9 * 3600);
        assertThat(Duration.between(now, pricedAt.toInstant())).isLessThan(Duration.ofSeconds(30));

        JsonNode floorReached = page.get("items").get(3);
        assertThat(floorReached.get("currentUnitPrice").asInt()).isEqualTo(60000);
        assertThat(floorReached.get("discountRate").asInt()).isEqualTo(54);
        assertThat(floorReached.get("dutch").get("floorPrice").asInt()).isEqualTo(60000);
        assertThat(floorReached.get("dutch").get("nextUnitPrice").isNull()).isTrue();
        assertThat(floorReached.get("dutch").get("nextDropAt").isNull()).isTrue();

        JsonNode dropping = page.get("items").get(0);
        assertThat(dropping.get("currentUnitPrice").asInt()).isEqualTo(80000);
        assertThat(dropping.get("discountRate").asInt()).isEqualTo(39);
        assertThat(dropping.get("dutch").get("nextUnitPrice").asInt()).isEqualTo(70000);
        OffsetDateTime nextDropAt = OffsetDateTime.parse(dropping.get("dutch").get("nextDropAt").asString());
        // 25분 전 시작 → 다음 하락은 시작 + 30분 = 지금부터 5분 뒤.
        assertThat(Duration.between(pricedAt, nextDropAt)).isBetween(Duration.ofMinutes(4).plusSeconds(30), Duration.ofMinutes(5).plusSeconds(1));
        assertThat(dropping.get("type").asString()).isEqualTo("DUTCH");
        assertThat(dropping.get("status").asString()).isEqualTo("AVAILABLE");
        assertThat(dropping.get("performanceTitle").asString()).isEqualTo("홈 공연");
        assertThat(dropping.get("posterUrl").asString()).isEqualTo("http://posters.example.test/10101.jpg");
        assertThat(dropping.get("sessionStartsAt").asString()).isEqualTo("2099-09-12T19:00:00+09:00");
        assertThat(dropping.get("seatGrade").asString()).isEqualTo("R");
        assertThat(dropping.get("floor").asInt()).isEqualTo(1);
        assertThat(dropping.get("rowNo").asString()).isEqualTo("3");
        assertThat(dropping.get("quantity").asInt()).isEqualTo(2);
        assertThat(dropping.get("faceValue").asInt()).isEqualTo(132000);
        assertThat(dropping.has("description")).isFalse();
        assertThat(dropping.has("version")).isFalse();
        assertThat(page.get("items").findValues("listingId").stream().map(JsonNode::asLong).distinct().count()).isEqualTo(4);
    }

    @Test
    void defaultsToThreeAndAppliesLimitAfterSortingTheWholeEligibleSet() throws Exception {
        seedCatalogue();

        mvc.perform(get("/api/home/dutch-listings")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[0].listingId").value(10113))
                .andExpect(jsonPath("$.items[1].listingId").value(10111))
                .andExpect(jsonPath("$.items[2].listingId").value(10112));
        mvc.perform(get("/api/home/dutch-listings").param("limit", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.items[0].listingId").value(10113));
    }

    /**
     * 바닥에 닿은 매물은 빼지 않고 뒤로 민다. 현재가만으로 정렬하면 끝까지 내려간 매물이 곧 가장 싼 값이라
     * limit=3인 홈 구획이 그것들로 채워지고, 그러면 홈에 countdown이 한 줄도 남지 않는다.
     */
    @Test
    void putsFloorReachedListingsBehindTheOnesStillDropping() throws Exception {
        // 바닥에 닿은 둘(60,000)이 내려가는 중인 하나(90,000)보다 싸다. 현재가만 보면 이 둘이 앞선다.
        dutch(10131, SELLER_50, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(200), null);
        dutch(10132, SELLER_48, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(200), null);
        dutch(10133, SELLER_48, FUTURE_SESSION, "AVAILABLE", Duration.ofMinutes(15), null);

        String body = mvc.perform(get("/api/home/dutch-listings").param("limit", "3")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[0].listingId").value(10133))
                .andExpect(jsonPath("$.items[1].listingId").value(10131))
                .andExpect(jsonPath("$.items[2].listingId").value(10132))
                .andReturn().getResponse().getContentAsString();

        JsonNode items = mapper.readTree(body).get("items");
        // 맨 앞은 아직 내려가는 중이라 다음 가격과 다음 시각이 있다 — 홈 카드의 countdown이 여기서 나온다.
        assertThat(items.get(0).get("currentUnitPrice").asInt()).isEqualTo(90000);
        assertThat(items.get(0).get("dutch").get("nextUnitPrice").asInt()).isEqualTo(80000);
        // 뒤 둘은 바닥이다. 빠지지 않고 뒤에 남는다.
        assertThat(items.get(1).get("currentUnitPrice").asInt()).isEqualTo(60000);
        assertThat(items.get(1).get("dutch").get("nextDropAt").isNull()).isTrue();
        assertThat(items.get(2).get("dutch").get("nextDropAt").isNull()).isTrue();
    }

    @Test
    void emptyEligibleSetIsAnEmptyPageWithAClock() throws Exception {
        mvc.perform(get("/api/home/dutch-listings")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.pricedAt").isString())
                .andExpect(header().string("Cache-Control", "no-store"));
    }

    @Test
    void validatesLimitAndRejectsUnknownOrRepeatedKeys() throws Exception {
        // 상한이 12에서 100으로 올랐다(LIST-DUTCH-009) — 전체보기가 커서로 끝까지 받는다.
        mvc.perform(get("/api/home/dutch-listings").param("limit", "100")).andExpect(status().isOk());
        for (String limit : new String[] {"0", "101", "abc", "1.5", ""}) {
            mvc.perform(get("/api/home/dutch-listings").param("limit", limit)).andExpect(status().isUnprocessableContent())
                    .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.fieldErrors[0].field").value("limit"));
        }
        mvc.perform(get("/api/home/dutch-listings").param("cursor", "abc")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mvc.perform(get("/api/home/dutch-listings").param("type", "DUTCH")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/home/dutch-listings").param("limit", "1", "2")).andExpect(status().isBadRequest());
    }


    /** AC-LIST-DUTCH-009: 커서로 넘긴 페이지가 겹치지도 빠뜨리지도 않고, 마지막 페이지에서 멈춘다. */
    @Test
    void pagesThroughWithACursorWithoutRepeatingOrSkipping() throws Exception {
        seedCatalogue();

        // 적격 4건의 순서는 내려가는 중 셋(80,000 · 평점 5.0 → 4.8 → NULL)이 먼저고, 더 싼
        // 60,000짜리 최저가 도달(10114)이 맨 뒤다. 커서가 그 경계를 넘어가는지가 이 테스트의 요점이다.
        JsonNode first = mapper.readTree(mvc.perform(get("/api/home/dutch-listings").param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].listingId").value(10113))
                .andExpect(jsonPath("$.items[1].listingId").value(10111))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString());
        String cursor = first.get("nextCursor").asString();
        assertThat(cursor).isNotBlank();

        // 2페이지는 1페이지 마지막 다음부터다. 평점 타이브레이크(5.0 → 4.8 → NULL)를 그대로 잇는다.
        JsonNode second = mapper.readTree(mvc.perform(get("/api/home/dutch-listings")
                        .param("limit", "2").param("cursor", cursor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].listingId").value(10112))
                .andExpect(jsonPath("$.items[1].listingId").value(10114))
                // 마지막 페이지다 — 커서를 더 주면 클라이언트가 같은 페이지를 무한히 다시 받는다.
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist())
                .andReturn().getResponse().getContentAsString());
        assertThat(second.get("pricedAt").asString()).isNotBlank();
    }

    /** {@code hasNext}와 {@code nextCursor != null}은 언제나 같아야 한다. */
    @Test
    void lastPageReportsNoNextEvenWhenItIsExactlyFull() throws Exception {
        seedCatalogue();

        mvc.perform(get("/api/home/dutch-listings").param("limit", "4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(4)))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
    }
    @Test
    void isPublicButRejectsInvalidTokensAndHidesTheViewersOwnListings() throws Exception {
        seedCatalogue();
        // 비로그인은 적격 매물을 모두 받는다. SELLER_48의 10111·10114가 들어 있다.
        mvc.perform(get("/api/home/dutch-listings").param("limit", "100")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].listingId").value(containsInAnyOrder(10111, 10112, 10113, 10114)));
        // SELLER_48로 로그인하면 자기 매물은 빠지고 다른 판매자의 매물만 남는다(LIST-HOME-003).
        mvc.perform(get("/api/home/dutch-listings").param("limit", "100")
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(SELLER_48, Role.USER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].listingId").value(containsInAnyOrder(10112, 10113)));

        mvc.perform(get("/api/home/dutch-listings").header("Authorization", "Bearer not-a-token"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }
}
