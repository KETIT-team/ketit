package com.getit.performance;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * PERF-BROWSE-001·PERF-BROWSE-002: 공연 카드의 매물 집계와 공연별 매물 목록.
 *
 * <p>목록의 선별·정렬이 매물 검색과 같은 술어를 쓰는지도 여기서 지킨다 — 공연 카드가 말하는
 * 건수와 그걸 눌렀을 때 나오는 목록이 갈라지면 안 된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@Transactional
class PerformanceListingBrowseApiTest {

    private static final long PERF_A = 57001;
    private static final long PERF_B = 57002;
    private static final long PERF_C = 57003;
    private static final long SESSION_A1 = 57001;
    private static final long SESSION_A2 = 57002;
    private static final long SESSION_B1 = 57003;
    private static final long SESSION_C1 = 57004;

    @Autowired private MockMvc mvc;
    @Autowired private JdbcClient jdbc;

    @BeforeEach
    void fixtures() {
        jdbc.sql("""
                INSERT INTO `user` (id,email,password_hash,nickname,review_score,created_at,updated_at)
                VALUES (57001,'browse-one@example.test','test','탐색하나',4.80,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance (id,kopis_id,title,genre,venue_name,starts_on,ends_on,created_at,updated_at)
                VALUES (57001,'BROWSE57A','탐색 공연 A','대중음악','A 공연장','2026-09-01','2026-09-30',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (57002,'BROWSE57B','탐색 공연 B','뮤지컬','B 공연장','2026-09-02','2026-09-30',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (57003,'BROWSE57C','탐색 공연 C','연극','C 공연장','2026-09-03','2026-09-30',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance_session (id,performance_id,starts_at,created_at) VALUES
                  (57001,57001,'2026-09-12 10:00:00',UTC_TIMESTAMP(6)),
                  (57002,57001,'2026-09-14 10:00:00',UTC_TIMESTAMP(6)),
                  (57003,57002,'2026-09-12 11:00:00',UTC_TIMESTAMP(6)),
                  (57004,57003,'2026-09-12 12:00:00',UTC_TIMESTAMP(6))
                """).update();
    }

    @Test
    @DisplayName("AC-PERF-BROWSE-001: 매물 있는 공연만 좁히고, NORMAL 최저가와 더치 현재가를 포함한 최저가를 함께 싣는다")
    void listsPerformancesWithListingRollup() throws Exception {
        normal(1, SESSION_A1, 40000);
        normal(2, SESSION_A2, 55000);
        dutch(3, SESSION_A1);
        dutch(4, SESSION_C1);

        // 기본값은 카탈로그 전체다 — 매물이 0건인 B도 나온다.
        mvc.perform(get("/api/performances").param("q", "탐색 공연").param("limit", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[0].id").value(PERF_A))
                .andExpect(jsonPath("$.items[0].availableListingCount").value(3))
                .andExpect(jsonPath("$.items[0].lowestNormalPrice").value(40000))
                .andExpect(jsonPath("$.items[0].dutchListingCount").value(1))
                // 더치 현재가 25,000(시작 50,000 · 51분 경과 · 10분마다 5,000)이 NORMAL 40,000보다 싸다
                .andExpect(jsonPath("$.items[0].lowestUnitPrice").value(25000))
                .andExpect(jsonPath("$.items[1].id").value(PERF_B))
                .andExpect(jsonPath("$.items[1].availableListingCount").value(0))
                .andExpect(jsonPath("$.items[1].lowestNormalPrice", nullValue()))
                .andExpect(jsonPath("$.items[1].dutchListingCount").value(0))
                .andExpect(jsonPath("$.items[1].lowestUnitPrice", nullValue()));

        // 좁히면 매물 0건인 B만 빠진다. C는 DUTCH뿐이라 최저가가 null이고 0이나 정가로 대체되지 않는다.
        mvc.perform(get("/api/performances")
                        .param("q", "탐색 공연")
                        .param("hasAvailableListings", "true")
                        .param("limit", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].id").value(PERF_A))
                .andExpect(jsonPath("$.items[1].id").value(PERF_C))
                .andExpect(jsonPath("$.items[1].availableListingCount").value(1))
                .andExpect(jsonPath("$.items[1].lowestNormalPrice", nullValue()))
                .andExpect(jsonPath("$.items[1].dutchListingCount").value(1))
                .andExpect(jsonPath("$.items[1].lowestUnitPrice").value(25000));
    }

    @Test
    @DisplayName("집계는 검색과 같은 술어를 쓴다 — SOLD·숨김 매물은 건수에도 목록에도 없다")
    void rollupUsesTheSearchPredicate() throws Exception {
        normal(1, SESSION_A1, 40000);
        normal(2, SESSION_A1, 41000);
        normal(3, SESSION_A1, 42000);
        jdbc.sql("UPDATE listing SET status = 'SOLD' WHERE id = 2").update();
        jdbc.sql("UPDATE listing SET deleted_at = UTC_TIMESTAMP(6) WHERE id = 3").update();

        mvc.perform(get("/api/performances").param("q", "탐색 공연 A"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].availableListingCount").value(1))
                .andExpect(jsonPath("$.items[0].lowestNormalPrice").value(40000));
        mvc.perform(get("/api/performances/" + PERF_A + "/listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].listingId").value(1));
    }

    @Test
    @DisplayName("AC-PERF-BROWSE-002: 그 공연의 매물만 낮은가격순으로, 더치는 조회 시각 계산가로 줄 선다")
    void listsListingsOfOnePerformance() throws Exception {
        normal(1, SESSION_A1, 50000);
        normal(2, SESSION_A2, 30000);
        dutch(3, SESSION_A1);
        normal(4, SESSION_A1, 10000);
        jdbc.sql("UPDATE listing SET status = 'SOLD' WHERE id = 4").update();
        normal(5, SESSION_B1, 20000);

        mvc.perform(get("/api/performances/" + PERF_A + "/listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                // 더치 현재가 25,000원이 저장 컬럼이 아니라 계산식으로 맨 앞자리를 잡는다.
                .andExpect(jsonPath("$.items[0].listingId").value(3))
                .andExpect(jsonPath("$.items[0].unitPrice").value(25000))
                .andExpect(jsonPath("$.items[1].listingId").value(2))
                .andExpect(jsonPath("$.items[2].listingId").value(1))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.clearedSelections").doesNotExist());

        // 회차로 좁혀도 같은 선별·정렬 술어를 그대로 쓴다.
        mvc.perform(get("/api/performances/" + PERF_A + "/listings")
                        .param("sessionId", String.valueOf(SESSION_A2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].listingId").value(2));
    }

    @Test
    @DisplayName("AC-PERF-BROWSE-002: 좌석 등급을 지목하면 그 등급만 같은 술어로 남기고, 회차와 함께 걸 수 있다")
    void narrowsBySeatGrade() throws Exception {
        normal(1, SESSION_A1, 50000, "VIP");
        normal(2, SESSION_A1, 30000, "R");
        normal(3, SESSION_A2, 40000, "VIP");
        dutch(4, SESSION_A1);
        normal(5, SESSION_B1, 20000, "VIP");

        // 더치(VIP, 현재가 25,000원)가 여전히 맨 앞이고 다른 공연의 VIP는 없다.
        mvc.perform(get("/api/performances/" + PERF_A + "/listings").param("seatGrade", "VIP"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[0].listingId").value(4))
                .andExpect(jsonPath("$.items[1].listingId").value(3))
                .andExpect(jsonPath("$.items[2].listingId").value(1));

        mvc.perform(get("/api/performances/" + PERF_A + "/listings")
                        .param("sessionId", String.valueOf(SESSION_A2))
                        .param("seatGrade", "VIP"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].listingId").value(3));

        // 정확 일치다. 대소문자가 다른 등급은 다른 등급이다.
        mvc.perform(get("/api/performances/" + PERF_A + "/listings").param("seatGrade", "vip"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("없는 등급은 오류가 아니라 0건이고, 빈 값·30자 초과는 422다")
    void seatGradeValidation() throws Exception {
        normal(1, SESSION_A1, 50000, "VIP");
        mvc.perform(get("/api/performances/" + PERF_A + "/listings").param("seatGrade", "S"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/performances/" + PERF_A + "/listings").param("seatGrade", "가".repeat(31)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("seatGrade"));
        mvc.perform(get("/api/performances/" + PERF_A + "/listings").param("seatGrade", " "))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("seatGrade"));
        // 30자까지는 받는다(listing.seat_grade VARCHAR(30)).
        mvc.perform(get("/api/performances/" + PERF_A + "/listings").param("seatGrade", "가".repeat(30)))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("커서를 이어 받아도 같은 등급만 이어진다")
    void cursorKeepsSeatGrade() throws Exception {
        normal(1, SESSION_A1, 10000, "VIP");
        normal(2, SESSION_A1, 20000, "R");
        normal(3, SESSION_A1, 30000, "VIP");
        normal(4, SESSION_A1, 40000, "R");
        normal(5, SESSION_A1, 50000, "VIP");

        String first = mvc.perform(get("/api/performances/" + PERF_A + "/listings")
                        .param("seatGrade", "VIP").param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].listingId").value(1))
                .andExpect(jsonPath("$.items[1].listingId").value(3))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();
        String cursor = JsonPath.read(first, "$.nextCursor");

        mvc.perform(get("/api/performances/" + PERF_A + "/listings")
                        .param("seatGrade", "VIP").param("limit", "2").param("cursor", cursor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].listingId").value(5))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("매물 0건인 공연은 빈 목록이고, 없는 공연만 404다")
    void emptyIsNotNotFound() throws Exception {
        mvc.perform(get("/api/performances/" + PERF_B + "/listings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/performances/99999999/listings"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PERFORMANCE_NOT_FOUND"));
    }

    @Test
    @DisplayName("검색 전용 필터는 400, 다른 공연의 회차는 422다")
    void rejectsSearchOnlyFiltersAndForeignSession() throws Exception {
        // SRCH-FLT-001의 열 필터는 이 경로에 없다. 공연은 필터가 아니라 진입점이다.
        mvc.perform(get("/api/performances/" + PERF_A + "/listings").param("seatGrades", "VIP"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mvc.perform(get("/api/performances/" + PERF_A + "/listings")
                        .param("sessionId", String.valueOf(SESSION_B1)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("sessionId"));
        mvc.perform(get("/api/performances/" + PERF_A + "/listings").param("limit", "101"))
                .andExpect(status().isUnprocessableContent());
    }

    private void normal(long id, long session, int price) {
        normal(id, session, price, "VIP");
    }

    private void normal(long id, long session, int price, String seatGrade) {
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                  seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                VALUES (:id,57001,:session,'NORMAL',2,'RESERVED',:grade,1,'A','12','[8,9]',TRUE,
                  '["PIN","ONSITE"]',:price,100000,FALSE,'AVAILABLE',0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                """).param("id", id).param("session", session).param("price", price).param("grade", seatGrade).update();
    }

    /** 시작가 50,000원에서 10분마다 5,000원씩 51분 내렸으므로 조회 시각 현재가는 25,000원이다. */
    private void dutch(long id, long session) {
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                  seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                VALUES (:id,57001,:session,'DUTCH',2,'RESERVED','VIP',1,'A','12','[8,9]',TRUE,
                  '["PIN"]',NULL,100000,FALSE,'AVAILABLE',0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                """).param("id", id).param("session", session).update();
        jdbc.sql("""
                INSERT INTO listing_dutch VALUES (:id,50000,15000,5000,600,DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 51 MINUTE))
                """).param("id", id).update();
    }
}
