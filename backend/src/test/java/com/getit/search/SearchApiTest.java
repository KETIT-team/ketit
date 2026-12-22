package com.getit.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** SRCH-FLT-001–009, SRCH-OPT-001–006: 실제 MySQL JSON·시각·정렬 계약. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class SearchApiTest {
    @Autowired private MockMvc mvc;
    @MockitoSpyBean private JdbcClient jdbc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JwtTokenService tokens;
    @Autowired private SearchRepository repository;

    @BeforeEach
    void fixtures() {
        jdbc.sql("""
                INSERT INTO `user` (id,email,password_hash,nickname,review_score,created_at,updated_at)
                VALUES (56001,'search-one@example.test','test','검색하나',4.80,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (56002,'search-two@example.test','test','검색둘',NULL,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (56003,'search-three@example.test','test','검색셋',5.00,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance (id,kopis_id,title,genre,venue_name,starts_on,ends_on,created_at,updated_at)
                VALUES (56001,'SEARCH56A','단독 콘서트','대중음악','테스트 공연장','2026-09-01','2026-09-30',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (56002,'SEARCH56B','다른 공연','뮤지컬','다른 공연장','2026-09-01','2026-09-30',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        // UTC 저장: KST 12일 오후/저녁, 14일 저녁, 13일 오전(UTC 전날), 정오, 18시.
        jdbc.sql("""
                INSERT INTO performance_session (id,performance_id,starts_at,created_at) VALUES
                  (56001,56001,'2026-09-12 06:00:00',UTC_TIMESTAMP(6)),
                  (56002,56001,'2026-09-12 10:00:00',UTC_TIMESTAMP(6)),
                  (56003,56001,'2026-09-14 10:00:00',UTC_TIMESTAMP(6)),
                  (56004,56002,'2026-09-12 15:00:00',UTC_TIMESTAMP(6)),
                  (56005,56002,'2026-09-13 03:00:00',UTC_TIMESTAMP(6)),
                  (56006,56002,'2026-09-13 09:00:00',UTC_TIMESTAMP(6))
                """).update();
    }

    @Test
    void datetimeRangeAndTimeAreIndependentAndEmptyEndDateDoesNotWidenRange() throws Exception {
        listing(1, 56001, 30000); listing(2, 56002, 30000); listing(3, 56003, 30000);
        mvc.perform(get("/api/search/listings").param("dateFrom", "2026-09-12").param("dateTo", "2026-09-13").param("time", "EVENING"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].listingId").value(2))
                .andExpect(jsonPath("$.items[0].sessionStartsAt").value("2026-09-12T19:00:00+09:00"))
                .andExpect(jsonPath("$.clearedSelections").isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"MORNING,4", "AFTERNOON,5", "EVENING,6"})
    void kstMidnightNoonAndEveningBoundaries(String time, int expected) throws Exception {
        listing(4, 56004, 10000); listing(5, 56005, 10000); listing(6, 56006, 10000);
        mvc.perform(get("/api/search/listings").param("dateFrom", "2026-09-13").param("dateTo", "2026-09-13").param("time", time))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].listingId").value(expected));
        var dates = read("/api/search/filter-options").path("options").path("dates");
        assertThat(dates.size()).isEqualTo(1);
        assertThat(dates.get(0).path("value").asText()).isEqualTo("2026-09-13");
        assertThat(dates.get(0).path("label").asText()).isEqualTo("9월 13일 (일)");
        assertThat(dates.get(0).path("count").asInt()).isEqualTo(3);
    }

    @Test
    void priceThenScoreThenIdCursorIncludesNullScoreWithoutDuplicates() throws Exception {
        listing(1, 56002, 50000); listing(2, 56002, 50000); listing(3, 56002, 50000);
        listing(4, 56002, 40000); listing(5, 56002, 50000); listing(6, 56002, 60000);
        jdbc.sql("UPDATE listing SET seller_id = 56002 WHERE id IN (3,5)").update();
        jdbc.sql("UPDATE listing SET seller_id = 56003 WHERE id = 4").update();
        List<Long> ids = new ArrayList<>();
        String cursor = null;
        do {
            var req = get("/api/search/listings").param("limit", "1");
            if (cursor != null) req.param("cursor", cursor);
            JsonNode page = mapper.readTree(mvc.perform(req).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            ids.add(page.path("items").get(0).path("listingId").asLong());
            cursor = page.path("nextCursor").isNull() ? null : page.path("nextCursor").asText();
            if (cursor != null) {
                JsonNode payload = mapper.readTree(java.util.Base64.getUrlDecoder().decode(cursor));
                assertThat(payload.has("unitPrice") && payload.has("reviewScore") && payload.has("id")).isTrue();
            }
            assertThat(ids.size()).isLessThanOrEqualTo(6);
        } while (cursor != null);
        assertThat(ids).containsExactly(4L, 1L, 2L, 3L, 5L, 6L);
    }

    @Test
    void dutchSqlPriceIsLiveAndNeverStored() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000);
        jdbc.sql("UPDATE listing SET type = 'DUTCH', price = NULL WHERE id = 2").update();
        jdbc.sql("""
                INSERT INTO listing_dutch VALUES (2,50000,15000,5000,600,DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 51 MINUTE))
                """).update();
        mvc.perform(get("/api/search/listings"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].listingId").value(2))
                .andExpect(jsonPath("$.items[0].unitPrice").value(25000));
        assertThat(jdbc.sql("SELECT price IS NULL FROM listing WHERE id = 2").query(Boolean.class).single()).isTrue();
        jdbc.sql("UPDATE listing_dutch SET started_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1000 MINUTE) WHERE listing_id = 2").update();
        mvc.perform(get("/api/search/listings"))
                .andExpect(jsonPath("$.items[0].unitPrice").value(15000));
    }

    /** AC-SRCH-FLT-012: 장당 상한은 조회 시각 유효단가로 비교한다. DUTCH는 지금 현재가다. */
    @Test
    void maxUnitPriceComparesTheLiveUnitPriceIncludingDutch() throws Exception {
        listing(1, 56002, 90000); listing(2, 56002, 100000); listing(3, 56002, 110000); listing(4, 56002, 30000);
        jdbc.sql("UPDATE listing SET type = 'DUTCH', price = NULL WHERE id = 4").update();
        // 시작가 130,000원, 10분마다 5,000원. 75분 지났으니 7번 내려 95,000원이다.
        jdbc.sql("INSERT INTO listing_dutch VALUES (4,130000,50000,5000,600,DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 75 MINUTE))").update();
        mvc.perform(get("/api/search/listings").param("maxUnitPrice", "100000")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].listingId").value(1))
                .andExpect(jsonPath("$.items[1].listingId").value(4))
                .andExpect(jsonPath("$.items[1].unitPrice").value(95000))
                .andExpect(jsonPath("$.items[2].listingId").value(2));
        mvc.perform(get("/api/search/filter-options").param("maxUnitPrice", "100000")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(3))
                .andExpect(jsonPath("$.clearedSelections").isEmpty());
        mvc.perform(get("/api/search/listings").param("maxUnitPrice", "0")).andExpect(status().isUnprocessableContent());
    }

    /** AC-SRCH-FLT-013: 관람연령이 나이보다 높은 공연만 빠지고, 관람연령을 모르는 공연은 남는다. */
    @Test
    void viewerAgeDropsOnlyPerformancesKnownToBeTooOld() throws Exception {
        jdbc.sql("UPDATE performance SET min_age_months = 228 WHERE id = 56001").update();
        listing(1, 56001, 20000); listing(2, 56004, 20000);
        mvc.perform(get("/api/search/listings").param("viewerAge", "7")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(2));
        jdbc.sql("UPDATE performance SET min_age_months = 96 WHERE id = 56002").update();
        mvc.perform(get("/api/search/listings").param("viewerAge", "7")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
        mvc.perform(get("/api/search/listings").param("viewerAge", "8")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(get("/api/search/listings").param("viewerAge", "0")).andExpect(status().isUnprocessableContent());
    }

    /** AC-SRCH-FLT-009: 검색어는 출연진도 본다. */
    @Test
    void keywordAlsoMatchesTheCast() throws Exception {
        jdbc.sql("UPDATE performance SET cast_names = '조승우, 홍광호 등' WHERE id = 56002").update();
        listing(1, 56001, 20000); listing(2, 56004, 20000);
        mvc.perform(get("/api/search/listings").param("keyword", "홍광호")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(2));
    }

    /** AC-SRCH-FLT-009: 검색어는 공연장명도 본다. */
    @Test
    void keywordAlsoMatchesTheVenueName() throws Exception {
        listing(1, 56001, 20000); listing(2, 56004, 20000);
        mvc.perform(get("/api/search/listings").param("keyword", "테스트 공연장")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].listingId").value(1));
    }

    @Test
    void dutchTickBoundaryUsesFloorNotRounding() {
        listing(1, 56002, 30000);
        jdbc.sql("UPDATE listing SET type = 'DUTCH', price = NULL WHERE id = 1").update();
        jdbc.sql("INSERT INTO listing_dutch VALUES (1,50000,15000,5000,600,'2026-09-01 00:00:00')").update();
        SearchFilters empty = SearchQuery.filters(java.util.Map.of(), true);
        assertThat(repository.search(empty, null, 20, Instant.parse("2026-09-01T00:09:59.999999Z")).getFirst().listing().unitPrice()).isEqualTo(50000);
        assertThat(repository.search(empty, null, 20, Instant.parse("2026-09-01T00:10:00Z")).getFirst().listing().unitPrice()).isEqualTo(45000);
        assertThat(repository.search(empty, null, 20, Instant.parse("2026-08-31T23:59:00Z")).getFirst().listing().unitPrice()).isEqualTo(50000);
    }

    @Test
    void allSeatAndEntryNumbersMustPassAndAdjacentExcludesStanding() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000); listing(3, 56002, 30000); listing(4, 56002, 30000);
        jdbc.sql("UPDATE listing SET seat_numbers = '[8,30]' WHERE id = 2").update();
        jdbc.sql("""
                UPDATE listing SET seat_type = 'STANDING', seat_grade = '스탠딩 A', floor = NULL,
                 zone = NULL, row_no = NULL, seat_numbers = NULL, entry_no = '[8,40]', seller_attested_adjacent = FALSE WHERE id = 3
                """).update();
        jdbc.sql("UPDATE listing SET seat_numbers = '[2,3]', seller_attested_adjacent = FALSE WHERE id = 4").update();
        mvc.perform(get("/api/search/listings").param("maxFrontNumber", "10"))
                .andExpect(status().isOk()).andExpect(values("/items", "listingId", 1, 4));
        mvc.perform(get("/api/search/listings").param("adjacentOnly", "true"))
                .andExpect(status().isOk()).andExpect(values("/items", "listingId", 1, 2));
        jdbc.sql("UPDATE listing SET entry_no = '[2,3]' WHERE id = 3").update();
        mvc.perform(get("/api/search/listings").param("maxFrontNumber", "10"))
                .andExpect(values("/items", "listingId", 1, 3, 4));
    }

    @Test
    void quantityIsExactAndDeliveryIsIntersection() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000); listing(3, 56002, 30000);
        jdbc.sql("UPDATE listing SET quantity = 3, seat_numbers = '[1,2,3]' WHERE id = 2").update();
        jdbc.sql("UPDATE listing SET delivery = '[\"SHIPPING\"]' WHERE id = 3").update();
        mvc.perform(get("/api/search/listings").param("quantity", "2").param("deliveryMethods", "PIN,ONSITE"))
                .andExpect(status().isOk()).andExpect(values("/items", "listingId", 1));
    }

    @Test
    void hiddenAndAllUnavailableStatusesAreExcludedFromEveryFacet() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000);
        int id = 3;
        for (String state : List.of("RESERVED", "PAYMENT_PENDING", "SUSPENDED_BY_POLICY", "SOLD", "AVAILABLE")) {
            listing(id, 56003, 100);
            jdbc.sql("UPDATE listing SET status = :status, floor = 3, zone = '숨김', seat_grade = '숨김등급', quantity = 9, delivery = '[\"OTHER\"]' WHERE id = :id")
                    .param("status", state).param("id", id).update();
            if (state.equals("AVAILABLE")) jdbc.sql("UPDATE listing SET deleted_at = UTC_TIMESTAMP(6) WHERE id = :id").param("id", id).update();
            id++;
        }
        mvc.perform(get("/api/search/listings")).andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(2)));
        mvc.perform(get("/api/search/filter-options"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.totalCount").value(2))
                .andExpect(jsonPath("$.options.floors", hasSize(1))).andExpect(jsonPath("$.options.floors[0].count").value(2))
                .andExpect(values("/options/zones", "value", "A"))
                .andExpect(values("/options/seatGrades", "value", "VIP"))
                .andExpect(values("/options/quantities", "value", 2))
                .andExpect(values("/options/deliveryMethods", "value", "ONSITE", "PIN"))
                .andExpect(values("/options/dates", "value", "2026-09-12"));
    }

    @Test
    void facetsExcludeOwnFilterAndPreserveGradeFloorZoneChain() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000); listing(3, 56002, 30000); listing(4, 56002, 30000);
        jdbc.sql("UPDATE listing SET floor = 2, zone = 'B' WHERE id = 2").update();
        jdbc.sql("UPDATE listing SET seat_grade = 'P', floor = 3, zone = '가' WHERE id IN (3,4)").update();
        jdbc.sql("UPDATE listing SET zone = '나' WHERE id = 4").update();
        mvc.perform(get("/api/search/filter-options").param("seatGrades", "VIP").param("floors", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(values("/options/floors", "value", 1, 2))
                .andExpect(values("/options/zones", "value", "A"))
                .andExpect(jsonPath("$.options.floors[0].label").value("1층 (1F)"));
        mvc.perform(get("/api/search/filter-options").param("seatTypes", "RESERVED").param("seatGrades", "P").param("floors", "3"))
                .andExpect(values("/options/floors", "value", 3))
                .andExpect(values("/options/zones", "value", "가", "나"));
    }

    @Test
    void soldOptionIsNotCachedAndBothApisClearOnlyDisappearedElements() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000);
        jdbc.sql("UPDATE listing SET zone = 'C' WHERE id = 2").update();
        mvc.perform(get("/api/search/filter-options").param("zones", "A,C"))
                .andExpect(jsonPath("$.totalCount").value(2)).andExpect(jsonPath("$.clearedSelections").isEmpty());
        jdbc.sql("UPDATE listing SET status = 'SOLD' WHERE id = 2").update();
        for (String path : List.of("/api/search/listings", "/api/search/filter-options")) {
            mvc.perform(get(path).param("zones", "A,C"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.clearedSelections", hasSize(1)))
                    .andExpect(jsonPath("$.clearedSelections[0].filter").value("zones"))
                    .andExpect(jsonPath("$.clearedSelections[0].value").value("C"))
                    .andExpect(jsonPath("$.clearedSelections[0].reason").value("OPTION_DISAPPEARED"));
        }
        mvc.perform(get("/api/search/filter-options").param("zones", "C"))
                .andExpect(jsonPath("$.appliedFilters.zones").isEmpty()).andExpect(jsonPath("$.totalCount").value(1));
    }

    @Test
    void twoAxesDisappearingAtOnceClearsNothingAndReturnsZero() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000);
        jdbc.sql("UPDATE listing SET zone = 'C', floor = 2 WHERE id = 2").update();
        // 한 축만 사라지면 지금까지대로 해제한다 — 2번 매물에 구역 C가 있으므로 A만 유령이다.
        mvc.perform(get("/api/search/filter-options").param("zones", "A,C").param("floors", "2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.clearedSelections", hasSize(1)))
                .andExpect(jsonPath("$.clearedSelections[0].filter").value("zones"));
        // 구역 C와 층 1을 함께 걸면 두 축이 동시에 사라진다. 전부 해제해 전체 2건을 내놓는 대신 0건이다.
        for (String path : List.of("/api/search/listings", "/api/search/filter-options")) {
            mvc.perform(get(path).param("zones", "C").param("floors", "1"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.clearedSelections").isEmpty());
        }
        mvc.perform(get("/api/search/filter-options").param("zones", "C").param("floors", "1"))
                .andExpect(jsonPath("$.totalCount").value(0))
                .andExpect(jsonPath("$.appliedFilters.zones[0]").value("C"))
                .andExpect(jsonPath("$.appliedFilters.floors[0]").value(1));
        mvc.perform(get("/api/search/listings").param("zones", "C").param("floors", "1"))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void standingOnlyOmitsFloorKeyAndDoesNotApplyFloorCondition() throws Exception {
        listing(1, 56002, 30000);
        jdbc.sql("""
                UPDATE listing SET seat_type = 'STANDING', seat_grade = '스탠딩 A', floor = NULL,
                 zone = NULL, row_no = NULL, seat_numbers = NULL, entry_no = '[8,9]', seller_attested_adjacent = FALSE WHERE id = 1
                """).update();
        mvc.perform(get("/api/search/filter-options").param("seatTypes", "STANDING").param("floors", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.options.floors").doesNotExist())
                .andExpect(jsonPath("$.appliedFilters.floors").isEmpty());
        mvc.perform(get("/api/search/listings").param("seatTypes", "STANDING").param("floors", "1"))
                .andExpect(jsonPath("$.items", hasSize(1))).andExpect(jsonPath("$.items[0].floor").isEmpty())
                .andExpect(jsonPath("$.items[0].zone").isEmpty()).andExpect(jsonPath("$.items[0].rowNo").isEmpty());
    }

    @Test
    void keywordMatchesTitleOrDescriptionAndEscapesLikeWildcards() throws Exception {
        listing(1, 56002, 30000); listing(2, 56004, 30000); listing(3, 56004, 30000);
        jdbc.sql("UPDATE listing SET description = '단독석 100%_좋음!' WHERE id = 2").update();
        mvc.perform(get("/api/search/listings").param("keyword", "단독"))
                .andExpect(values("/items", "listingId", 1, 2));
        mvc.perform(get("/api/search/listings").param("keyword", "%_"))
                .andExpect(values("/items", "listingId", 2));
        mvc.perform(get("/api/search/listings").param("keyword", "' OR 1=1 --"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void freeInputFiltersAreNeverClearedWhenNoResults() throws Exception {
        listing(1, 56002, 30000);
        mvc.perform(get("/api/search/filter-options").param("keyword", "존재하지않음").param("maxFrontNumber", "1").param("adjacentOnly", "true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(0))
                .andExpect(jsonPath("$.appliedFilters.keyword").value("존재하지않음"))
                .andExpect(jsonPath("$.appliedFilters.maxFrontNumber").value(1))
                .andExpect(jsonPath("$.appliedFilters.adjacentOnly").value(true))
                .andExpect(jsonPath("$.clearedSelections").isEmpty());
    }

    @Test
    void responsesArePublicIdenticalAndDoNotExposePrivateColumns() throws Exception {
        listing(1, 56002, 30000);
        String token = tokens.issueAccessToken(56001L, Role.USER);
        for (String path : List.of("/api/search/listings", "/api/search/filter-options")) {
            JsonNode anonymous = read(path);
            JsonNode authenticated = mapper.readTree(mvc.perform(get(path).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            assertThat(authenticated).isEqualTo(anonymous);
            mvc.perform(get(path).header("Authorization", "Bearer invalid"))
                    .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        }
        JsonNode item = read("/api/search/listings").path("items").get(0);
        assertThat(item.propertyNames()).containsExactlyInAnyOrder("listingId", "type", "performanceId", "performanceTitle", "genre",
                "sessionId", "sessionStartsAt", "venueName", "seatType", "seatGrade", "floor", "zone", "rowNo", "quantity",
                "sellerAttestedAdjacent", "delivery", "unitPrice", "faceValue", "negotiable", "status", "version", "createdAt");
    }

    /** 매물은 지하(-10층)부터 등록된다(LIST-REG-008). 필터가 보여 준 층은 그대로 골라져야 한다. */
    @Test
    void basementFloorOfferedAsOptionCanBeSelected() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000);
        jdbc.sql("UPDATE listing SET floor = -1 WHERE id = 1").update();
        mvc.perform(get("/api/search/filter-options")).andExpect(status().isOk())
                .andExpect(values("/options/floors", "value", -1, 1))
                .andExpect(jsonPath("$.options.floors[0].label").value("지하 1층 (B1)"));
        mvc.perform(get("/api/search/listings").param("floors", "-1")).andExpect(status().isOk())
                .andExpect(values("/items", "listingId", 1));
    }

    @ParameterizedTest
    @CsvSource({"price,100", "maxPrice,100", "rowNo,1", "performanceId,1", "cursor,invalid"})
    void malformedSearchIs400(String key, String value) throws Exception {
        mvc.perform(get("/api/search/listings").param(key, value)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @ParameterizedTest
    @CsvSource({"limit,101", "limit,0", "limit,abc", "sort,PRICE_DESC", "time,NIGHT", "seatTypes,OTHER", "deliveryMethods,DELIVERY",
            "maxFrontNumber,0", "quantity,-1", "floors,-11", "floors,100", "dateFrom,2026-02-30", "adjacentOnly,1",
            // 스키마에 있는 필드의 정수 아닌 값. 같은 필드가 값에 따라 400/422로 갈리던 결함(BE1 #8)
            "quantity,abc", "floors,1.5", "maxFrontNumber,no"})
    void invalidValueIs422(String key, String value) throws Exception {
        mvc.perform(get("/api/search/listings").param(key, value)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void rejectsInvalidRangesLengthsRepeatedKeysAndPaginationOnOptions() throws Exception {
        mvc.perform(get("/api/search/listings").param("dateFrom", "2026-09-13").param("dateTo", "2026-09-12"))
                .andExpect(status().isUnprocessableContent());
        for (String keyword : List.of("", " ", "가".repeat(201))) {
            mvc.perform(get("/api/search/listings").param("keyword", keyword)).andExpect(status().isUnprocessableContent());
        }
        mvc.perform(get("/api/search/listings").param("seatGrades", "가".repeat(31))).andExpect(status().isUnprocessableContent());
        mvc.perform(get("/api/search/listings").param("quantity", "1", "2")).andExpect(status().isBadRequest());
        for (String key : List.of("sort", "limit", "cursor")) {
            mvc.perform(get("/api/search/filter-options").param(key, "1")).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/search/listings").param("floors", "").param("seatTypes", "").param("zones", ""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void swaggerDocumentsBothPublicApisAndEveryFilter() throws Exception {
        JsonNode doc = read("/v3/api-docs");
        JsonNode search = doc.path("paths").path("/api/search/listings").path("get");
        JsonNode options = doc.path("paths").path("/api/search/filter-options").path("get");
        List<String> names = new ArrayList<>();
        search.path("parameters").forEach(p -> names.add(p.path("name").asText()));
        assertThat(names).containsExactlyInAnyOrder("dateFrom", "dateTo", "time", "seatTypes", "seatGrades", "floors", "zones",
                "maxFrontNumber", "quantity", "adjacentOnly", "keyword", "deliveryMethods", "genres", "performanceIds", "maxUnitPrice", "viewerAge", "sort", "cursor", "limit");
        assertThat(options.path("parameters").size()).isEqualTo(16);
        assertThat(search.path("security").isMissingNode() || search.path("security").isEmpty()).isTrue();
    }

    private JsonNode read(String path) throws Exception {
        return mapper.readTree(mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private ResultMatcher values(String pointer, String field, Object... expected) {
        return result -> {
            JsonNode array = mapper.readTree(result.getResponse().getContentAsString()).at(pointer);
            List<String> actual = new ArrayList<>();
            array.forEach(v -> actual.add(v.path(field).asText()));
            assertThat(actual).containsExactly(java.util.Arrays.stream(expected).map(Object::toString).toArray(String[]::new));
        };
    }

    @Test
    void stableOptionsUseSevenQueriesAndStandingUsesSix() throws Exception {
        listing(1, 56002, 30000);
        clearInvocations(jdbc);
        read("/api/search/filter-options");
        verify(jdbc, times(7)).sql(anyString());
        jdbc.sql("""
                UPDATE listing SET seat_type = 'STANDING', seat_grade = '스탠딩 A', floor = NULL,
                  row_no = NULL, zone = NULL, entry_no = '[8,9]', seat_numbers = NULL, seller_attested_adjacent = FALSE WHERE id = 1
                """).update();
        clearInvocations(jdbc);
        mvc.perform(get("/api/search/filter-options").param("seatTypes", "STANDING")).andExpect(status().isOk());
        verify(jdbc, times(6)).sql(anyString());
    }

    /** 검색은 고른 값이 아직 있는지만 확인하면 된다. 고르지 않은 축까지 세면 조회마다 매물 전체를 일곱 번 더 읽는다. */
    @Test
    void searchCountsOnlyTheAxesThatHaveASelection() throws Exception {
        listing(1, 56002, 30000);
        clearInvocations(jdbc);
        read("/api/search/listings");
        verify(jdbc, times(1)).sql(anyString());

        clearInvocations(jdbc);
        mvc.perform(get("/api/search/listings").param("seatGrades", "VIP").param("quantity", "2"))
                .andExpect(values("/items", "listingId", 1));
        verify(jdbc, times(3)).sql(anyString());
    }

    /** 옵션 집계는 조건이나 축이 쓰는 표만 붙인다. 회차는 일시·장르, 공연은 장르에만 필요하다. */
    @Test
    void optionsJoinOnlyTheTablesTheyRead() throws Exception {
        listing(1, 56002, 30000);
        clearInvocations(jdbc);
        read("/api/search/filter-options");
        assertThat(executedSql()).hasSize(7)
                .satisfies(all -> assertThat(all.stream().filter(sql -> sql.contains("JOIN performance_session "))).hasSize(2))
                .satisfies(all -> assertThat(all.stream().filter(sql -> sql.contains("JOIN performance "))).hasSize(1))
                .noneMatch(sql -> sql.contains("JOIN listing_dutch "));
    }

    /** SRCH-OPT-005: 축마다 혼자 사라졌을 때 두 API가 같은 값을 해제하고 나머지 조건으로 다시 찾는다. */
    @ParameterizedTest
    @CsvSource({"dateFrom,2026-09-20", "dateTo,2026-09-01", "time,MORNING", "seatTypes,STANDING", "seatGrades,없는등급",
        "floors,9", "zones,없는구역", "quantity,4", "deliveryMethods,SHIPPING", "genres,없는장르"})
    void eachAxisClearsTheSameWayInBothApis(String filter, String value) throws Exception {
        listing(1, 56002, 30000);
        for (String path : List.of("/api/search/listings", "/api/search/filter-options")) {
            var result = mvc.perform(get(path).param(filter, value)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.clearedSelections", hasSize(1)))
                    .andExpect(jsonPath("$.clearedSelections[0].filter").value(filter));
            if (path.endsWith("listings")) {
                result.andExpect(values("/items", "listingId", 1));
            } else {
                result.andExpect(jsonPath("$.totalCount").value(1));
            }
        }
    }

    /** 옵션이 아닌 조건도 공연·더치 표를 읽는다. 어느 조건에서도 건수가 실제 목록과 같아야 한다. */
    @ParameterizedTest
    @CsvSource({"maxUnitPrice,20000,2", "viewerAge,10,2 1", "keyword,다른 공연장,3", "dateFrom,2026-09-13,3",
        "genres,뮤지컬,3", "quantity,2,2 1 3"})
    void optionCountsMatchTheListForEveryKindOfCondition(String filter, String value, String expected) throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000); listing(3, 56004, 30000);
        jdbc.sql("UPDATE listing SET type = 'DUTCH', price = NULL WHERE id = 2").update();
        jdbc.sql("""
                INSERT INTO listing_dutch (listing_id,start_price,floor_price,step_amount,step_interval_sec,started_at)
                VALUES (2,30000,10000,10000,60,TIMESTAMPADD(HOUR,-1,UTC_TIMESTAMP(6)))
                """).update();
        jdbc.sql("UPDATE performance SET min_age_months = 228 WHERE id = 56002").update();
        // 더치 2번은 한 시간 전에 시작해 최저가 10,000원까지 내려왔다.
        Object[] ids = expected.split(" ");
        mvc.perform(get("/api/search/listings").param(filter, value))
                .andExpect(status().isOk()).andExpect(values("/items", "listingId", ids));
        mvc.perform(get("/api/search/filter-options").param(filter, value))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(ids.length));
    }

    /** 거래방식 배열에 같은 값이 두 번 들어 있어도 매물은 한 건이다. */
    @Test
    void duplicatedDeliveryValueCountsTheListingOnce() throws Exception {
        listing(1, 56002, 30000);
        jdbc.sql("UPDATE listing SET delivery = '[\"PIN\",\"PIN\"]' WHERE id = 1").update();
        mvc.perform(get("/api/search/filter-options")).andExpect(status().isOk())
                .andExpect(jsonPath("$.options.deliveryMethods", hasSize(1)))
                .andExpect(jsonPath("$.options.deliveryMethods[0].count").value(1));
    }

    @Test
    void combinesAllTenFiltersAndCountsMatchFinalResults() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 40000); listing(3, 56003, 10000);
        jdbc.sql("UPDATE listing SET floor = 2, zone = 'B' WHERE id = 2").update();
        for (String path : List.of("/api/search/listings", "/api/search/filter-options")) {
            var result = mvc.perform(get(path).param("dateFrom", "2026-09-12").param("dateTo", "2026-09-13")
                    .param("time", "EVENING").param("seatTypes", "RESERVED").param("seatGrades", "VIP")
                    .param("floors", "1").param("zones", "A").param("maxFrontNumber", "10")
                    .param("quantity", "2").param("adjacentOnly", "true").param("keyword", "단독")
                    .param("deliveryMethods", "PIN,ONSITE").param("genres", "대중음악"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.clearedSelections").isEmpty());
            if (path.endsWith("listings")) result.andExpect(values("/items", "listingId", 1));
            else result.andExpect(jsonPath("$.totalCount").value(1));
        }
    }

    @Test
    void absentDateRangeIsClearedAndOptionsAreReaggregated() throws Exception {
        listing(1, 56002, 30000);
        clearInvocations(jdbc);
        mvc.perform(get("/api/search/filter-options").param("dateFrom", "2026-09-20").param("dateTo", "2026-09-21"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.clearedSelections", hasSize(2)))
                .andExpect(jsonPath("$.appliedFilters.dateFrom").isEmpty()).andExpect(jsonPath("$.appliedFilters.dateTo").isEmpty());
        verify(jdbc, times(14)).sql(anyString());
    }

    @Test
    void invalidOrEmptyNumberArraysCannotMatchFrontLimit() throws Exception {
        listing(1, 56002, 30000); listing(2, 56002, 30000); listing(3, 56002, 30000);
        jdbc.sql("UPDATE listing SET seat_numbers = NULL WHERE id = 1").update();
        jdbc.sql("UPDATE listing SET seat_numbers = '[]' WHERE id = 2").update();
        jdbc.sql("UPDATE listing SET seat_numbers = '[8,null]' WHERE id = 3").update();
        mvc.perform(get("/api/search/listings").param("maxFrontNumber", "10"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    /** AC-SRCH-FLT-010: 적재 문자열 완전 일치, 장르 미상 공연의 매물은 어떤 선택에도 걸리지 않는다. */
    @Test
    void genreMatchesExactlyAndListingsWithoutGenreNeverMatchASelection() throws Exception {
        jdbc.sql("""
                INSERT INTO performance (id,kopis_id,title,genre,venue_name,starts_on,ends_on,created_at,updated_at)
                VALUES (56003,'SEARCH56C','장르 없는 공연',NULL,'테스트 공연장','2026-09-01','2026-09-30',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance_session (id,performance_id,starts_at,created_at)
                VALUES (56007,56003,'2026-09-12 10:00:00',UTC_TIMESTAMP(6))
                """).update();
        listing(1, 56002, 30000); listing(2, 56004, 30000); listing(3, 56007, 30000);

        mvc.perform(get("/api/search/listings").param("genres", "대중음악"))
                .andExpect(status().isOk()).andExpect(values("/items", "listingId", 1))
                .andExpect(jsonPath("$.items[0].genre").value("대중음악"));
        mvc.perform(get("/api/search/listings").param("genres", "대중음악,뮤지컬"))
                .andExpect(status().isOk()).andExpect(values("/items", "listingId", 1, 2));
        // 장르를 고르지 않은 조회에서만 장르 미상 매물이 나타난다.
        mvc.perform(get("/api/search/listings"))
                .andExpect(status().isOk()).andExpect(values("/items", "listingId", 1, 2, 3))
                .andExpect(jsonPath("$.items[2].genre").isEmpty());
        // 옵션 집계에는 장르가 있는 값만 담긴다.
        mvc.perform(get("/api/search/filter-options"))
                .andExpect(status().isOk()).andExpect(values("/options/genres", "value", "대중음악", "뮤지컬"))
                .andExpect(jsonPath("$.options.genres[0].count").value(1));
    }

    /** SRCH-FLT-010: enum이 아니므로 없는 값은 422가 아니라 SRCH-OPT-005의 자동 해제 대상이다. */
    @Test
    void unknownGenreIsClearedRatherThanRejected() throws Exception {
        listing(1, 56002, 30000);
        for (String path : List.of("/api/search/listings", "/api/search/filter-options")) {
            mvc.perform(get(path).param("genres", "없는장르")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.clearedSelections", hasSize(1)))
                    .andExpect(jsonPath("$.clearedSelections[0].filter").value("genres"))
                    .andExpect(jsonPath("$.clearedSelections[0].value").value("없는장르"))
                    .andExpect(jsonPath("$.clearedSelections[0].reason").value("OPTION_DISAPPEARED"));
        }
        mvc.perform(get("/api/search/listings").param("genres", "없는장르"))
                .andExpect(values("/items", "listingId", 1));
        mvc.perform(get("/api/search/listings").param("genres", "가".repeat(51)))
                .andExpect(status().isUnprocessableContent());
    }

    private List<String> executedSql() {
        var sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jdbc, org.mockito.Mockito.atLeastOnce()).sql(sql.capture());
        return sql.getAllValues();
    }

    private void listing(long id, long session, int price) {
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                  seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                VALUES (:id,56001,:session,'NORMAL',2,'RESERVED','VIP',1,'A','12','[8,9]',TRUE,
                  '["PIN","ONSITE"]',:price,100000,FALSE,'AVAILABLE',0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                """).param("id", id).param("session", session).param("price", price).update();
    }
}
