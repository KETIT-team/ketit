package com.getit.performance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.error.ApiException;
import com.getit.performance.PerformanceCursorCodec.PerformanceCursor;
import com.getit.performance.PerformanceCursorCodec.SessionCursor;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** 공연 목록·좌석등급·회차 공개 조회 계약. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PerformanceCatalogApiTest {

    private static final long SELLER = 60101L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private PerformanceCursorCodec cursorCodec;

    @Autowired
    private PerformanceSeatZoneService seatZoneService;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM listing WHERE seller_id = :seller").param("seller", SELLER).update();
        jdbcClient.sql("DELETE FROM performance_session").update();
        jdbcClient.sql("DELETE FROM performance").update();
        jdbcClient.sql("DELETE FROM `user` WHERE id = :seller").param("seller", SELLER).update();
    }

    @Test
    @DisplayName("공연 목록은 기간 겹침을 필터링하고 시작일과 id 순으로 커서 페이지를 만든다")
    void searchesCatalogWithCursor() throws Exception {
        insertPerformance(102, "레미제라블 앙코르", "뮤지컬", "예술의전당",
                "2026-10-05", "2026-10-20", false, "{}");
        insertPerformance(101, "레미제라블 내한공연", "뮤지컬", "블루스퀘어",
                "2026-09-01", "2026-09-30", false, "{}");
        insertPerformance(103, "다른 공연", "연극", "대학로",
                "2026-11-01", "2026-11-30", false, "{}");

        mockMvc.perform(get("/api/performances")
                        .param("q", "레미제라블")
                        .param("genre", "뮤지컬")
                        .param("startsFrom", "2026-09-15")
                        .param("startsTo", "2026-10-10")
                        .param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(101))
                .andExpect(jsonPath("$.items[0].kopisId").doesNotExist())
                .andExpect(jsonPath("$.nextCursor", notNullValue()))
                .andExpect(jsonPath("$.hasNext").value(true));

        String cursor = cursorCodec.encode(new PerformanceCursor(LocalDate.parse("2026-09-01"), 101));
        mockMvc.perform(get("/api/performances")
                        .param("q", "레미제라블")
                        .param("cursor", cursor)
                        .param("limit", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(102))
                .andExpect(jsonPath("$.nextCursor").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("검색어의 %와 _는 글자 그대로 찾는다")
    void wildcardCharactersInQueryAreLiteral() throws Exception {
        insertPerformance(101, "100% 라이브", "뮤지컬", "블루스퀘어", "2026-09-01", "2026-09-30", false, "{}");
        insertPerformance(102, "다른 공연", "연극", "대학로", "2026-09-01", "2026-09-30", false, "{}");

        mockMvc.perform(get("/api/performances").param("q", "%"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(101));
        mockMvc.perform(get("/api/performances").param("q", "_"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    @DisplayName("목록의 잘못된 값은 422, 알 수 없는 파라미터와 커서는 400이다")
    void validatesCatalogQuery() throws Exception {
        mockMvc.perform(get("/api/performances").param("q", ""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("q"));
        mockMvc.perform(get("/api/performances").param("startsFrom", "2026/09/01"))
                .andExpect(status().isUnprocessableContent());
        mockMvc.perform(get("/api/performances")
                        .param("startsFrom", "2026-10-01")
                        .param("startsTo", "2026-09-01"))
                .andExpect(status().isUnprocessableContent());
        mockMvc.perform(get("/api/performances").param("limit", "101"))
                .andExpect(status().isUnprocessableContent());
        mockMvc.perform(get("/api/performances").param("unknown", "value"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mockMvc.perform(get("/api/performances").param("cursor", "not-a-cursor"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("좌석 등급은 정가 내림차순, 동액이면 이름 오름차순으로 반환한다")
    void returnsSeatGrades() throws Exception {
        insertPerformance(201, "등급 공연", "뮤지컬", "공연장",
                "2026-09-01", "2026-09-30", true,
                "{\"S\": 88000, \"VIP\": 132000, \"R\": 88000}");

        mockMvc.perform(get("/api/performances/201/seat-grades"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seatGradeParsed").value(true))
                .andExpect(jsonPath("$.faceValueInputRequired").value(false))
                .andExpect(jsonPath("$.grades[0].name").value("VIP"))
                .andExpect(jsonPath("$.grades[1].name").value("R"))
                .andExpect(jsonPath("$.grades[2].name").value("S"));
    }

    @Test
    @DisplayName("파싱 실패 공연의 좌석 등급은 빈 배열이고 직접 입력이 필요하다")
    void returnsEmptySeatGradesWhenUnparsed() throws Exception {
        insertPerformance(202, "직접 입력 공연", null, null,
                "2026-09-01", "2026-09-30", false, "{}");

        mockMvc.perform(get("/api/performances/202/seat-grades"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seatGradeParsed").value(false))
                .andExpect(jsonPath("$.faceValueInputRequired").value(true))
                .andExpect(jsonPath("$.grades").isEmpty());
    }

    @Test
    @DisplayName("회차는 시작시각과 id 순이며 upcomingOnly는 미래 회차만 남긴다")
    void returnsUpcomingSessionsWithCursor() throws Exception {
        insertPerformance(301, "회차 공연", null, null,
                "2099-01-01", "2099-12-31", false, "{}");
        long pastId = insertSession(301, "2000-01-01 10:00:00");
        long firstFutureId = insertSession(301, "2099-09-15 10:30:00");
        long secondFutureId = insertSession(301, "2099-09-16 10:30:00");

        mockMvc.perform(get("/api/performances/301/sessions")
                        .param("upcomingOnly", "true")
                        .param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(firstFutureId))
                .andExpect(jsonPath("$.items[0].startsAt").value("2099-09-15T19:30:00+09:00"))
                .andExpect(jsonPath("$.nextCursor", notNullValue()))
                .andExpect(jsonPath("$.hasNext").value(true));

        String cursor = cursorCodec.encode(new SessionCursor(
                Instant.parse("2099-09-15T10:30:00Z"), firstFutureId));
        mockMvc.perform(get("/api/performances/301/sessions")
                        .param("upcomingOnly", "true")
                        .param("cursor", cursor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(secondFutureId))
                .andExpect(jsonPath("$.hasNext").value(false));

        mockMvc.perform(get("/api/performances/301/sessions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(pastId));
    }

    @Test
    @DisplayName("회차 조회는 없는 공연과 잘못된 boolean을 구분한다")
    void validatesSessionQuery() throws Exception {
        mockMvc.perform(get("/api/performances/999/sessions"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PERFORMANCE_NOT_FOUND"));
        mockMvc.perform(get("/api/performances/999/sessions").param("upcomingOnly", "yes"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("upcomingOnly"));
    }

    @Test
    @DisplayName("PERF-BROWSE-003: 장르 목록은 적재된 값에서 오고 공연 수를 함께 싣는다")
    void returnsLoadedGenresWithCounts() throws Exception {
        // 마켓 홈 탭이 `콘서트`·`뮤지컬`로 고정돼 있었고 적재분에 그 장르가 없어 두 탭이
        // 언제나 빈 목록이었다(S15P21B105-138). 그래서 목록은 적재된 값에서 와야 한다.
        insertPerformance(301, "연극 하나", "연극", "대학로", "2026-10-01", "2026-10-31", false, "{}");
        insertPerformance(302, "연극 둘", "연극", "대학로", "2026-10-01", "2026-10-31", false, "{}");
        insertPerformance(303, "연극 셋", "연극", "대학로", "2026-10-01", "2026-10-31", false, "{}");
        insertPerformance(304, "콘서트", "대중음악", "연남", "2026-10-01", "2026-10-31", false, "{}");
        insertPerformance(305, "장르 없는 공연", null, "미정", "2026-10-01", "2026-10-31", false, "{}");
        insertSeller();
        // 매물은 연극 하나와 대중음악에만 건다.
        insertAvailableListing(insertSession(301, "2026-10-05 19:30:00"));
        insertAvailableListing(insertSession(304, "2026-10-06 19:30:00"));
        insertSession(302, "2026-10-07 19:30:00");

        mockMvc.perform(get("/api/performances/genres"))
                .andExpect(status().isOk())
                // 공연 수 내림차순이다. 장르가 빈 공연은 고를 수 없으므로 담지 않는다.
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].genre").value("연극"))
                .andExpect(jsonPath("$.items[0].performanceCount").value(3))
                .andExpect(jsonPath("$.items[1].genre").value("대중음악"))
                .andExpect(jsonPath("$.items[1].performanceCount").value(1));

        // 거래 가능한 매물이 있는 공연만 세면 탭 건수와 목록 길이가 맞는다.
        mockMvc.perform(get("/api/performances/genres").param("hasAvailableListings", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].performanceCount").value(1))
                .andExpect(jsonPath("$.items[1].performanceCount").value(1));

        // 그 건수가 실제 목록 길이와 같은지 같은 술어로 확인한다.
        mockMvc.perform(get("/api/performances")
                        .param("genre", "연극")
                        .param("hasAvailableListings", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    @DisplayName("장르 목록도 스키마에 없는 파라미터는 400, 값이 boolean이 아니면 422다")
    void validatesGenreQuery() throws Exception {
        mockMvc.perform(get("/api/performances/genres").param("limit", "5"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/performances/genres").param("hasAvailableListings", "네"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("층·구역 후보는 구매 가능 매물에서만 모으고 두 축을 따로 센다")
    void returnsSeatOptionsFromAvailableListings() throws Exception {
        insertPerformance(401, "후보 공연", null, null, "2099-01-01", "2099-12-31", false, "{}");
        insertSeller();
        long sessionId = insertSession(401, "2099-09-15 10:30:00");
        insertSeatListing(sessionId, 2, "B구역", "AVAILABLE");
        insertSeatListing(sessionId, 1, "A구역", "AVAILABLE");
        insertSeatListing(sessionId, 1, "A구역", "AVAILABLE");
        // 팔린 매물의 층·구역은 후보가 아니다.
        insertSeatListing(sessionId, 3, "C구역", "SOLD");

        mockMvc.perform(get("/api/performances/401/seat-options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.performanceId").value(401))
                .andExpect(jsonPath("$.floors[0].value").value(1))
                .andExpect(jsonPath("$.floors[0].count").value(2))
                .andExpect(jsonPath("$.floors[1].value").value(2))
                .andExpect(jsonPath("$.floors.length()").value(2))
                // 건수 내림차순이라 두 건인 A구역이 앞이다.
                .andExpect(jsonPath("$.zones[0].value").value("A구역"))
                .andExpect(jsonPath("$.zones[1].value").value("B구역"))
                .andExpect(jsonPath("$.zones.length()").value(2));
    }

    @Test
    @DisplayName("매물이 없으면 빈 목록이고, 없는 공연은 404다")
    void seatOptionsSeparateEmptyFromMissing() throws Exception {
        insertPerformance(402, "매물 없는 공연", null, null, "2099-01-01", "2099-12-31", false, "{}");

        mockMvc.perform(get("/api/performances/402/seat-options"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.floors").isEmpty())
                .andExpect(jsonPath("$.zones").isEmpty());

        mockMvc.perform(get("/api/performances/999999/seat-options"))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("관리자가 정한 공연 구역은 매물 유무와 무관하게 입력 순서대로 공개한다")
    void returnsManagedSeatZonesInDisplayOrder() throws Exception {
        insertPerformance(403, "공식 구역 공연", null, null, "2099-01-01", "2099-12-31", false, "{}");
        jdbcClient.sql("""
                        INSERT INTO performance_seat_zone(performance_id, name, display_order)
                        VALUES (403, 'VIP석', 2), (403, 'R석', 0), (403, 'S석', 1)
                        """).update();

        mockMvc.perform(get("/api/performances/403/seat-zones"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.performanceId").value(403))
                .andExpect(jsonPath("$.zones[0]").value("R석"))
                .andExpect(jsonPath("$.zones[1]").value("S석"))
                .andExpect(jsonPath("$.zones[2]").value("VIP석"));
    }

    @Test
    @DisplayName("대소문자만 다른 구역명도 중복이다 — 저장하다 실패하지 않고 입력 오류로 알린다")
    void seatZonesDifferingOnlyInCaseAreDuplicates() {
        insertPerformance(404, "구역 중복 공연", null, null, "2099-01-01", "2099-12-31", false, "{}");

        assertThatThrownBy(() -> seatZoneService.replace(404, List.of("A구역", "a구역")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
        assertThat(seatZoneService.replace(404, List.of("A구역", "B구역")).zones()).containsExactly("A구역", "B구역");
    }

    private void insertSeatListing(long sessionId, int floor, String zone, String status) {
        jdbcClient.sql("""
                        INSERT INTO listing(seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                          seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                        VALUES(:seller,:session,'NORMAL',1,'RESERVED','R',:floor,:zone,'12','[8]',FALSE,
                          '["PIN"]',40000,100000,FALSE,:status,0,NOW(6),NOW(6))
                        """)
                .param("seller", SELLER).param("session", sessionId)
                .param("floor", floor).param("zone", zone).param("status", status)
                .update();
    }

    private void insertSeller() {
        jdbcClient.sql("""
                        INSERT INTO `user`(id,email,password_hash,nickname,created_at,updated_at)
                        VALUES(:id,'genre-seller@example.test','x','장르판매자',NOW(6),NOW(6))
                        """).param("id", SELLER).update();
    }

    private void insertAvailableListing(long sessionId) {
        jdbcClient.sql("""
                        INSERT INTO listing(seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                          seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                        VALUES(:seller,:session,'NORMAL',2,'RESERVED','R',1,'A','12','[8,9]',TRUE,
                          '["PIN"]',40000,100000,FALSE,'AVAILABLE',0,NOW(6),NOW(6))
                        """).param("seller", SELLER).param("session", sessionId).update();
    }

    private void insertPerformance(
            long id,
            String title,
            String genre,
            String venueName,
            String startsOn,
            String endsOn,
            boolean parsed,
            String prices) {
        jdbcClient.sql("""
                INSERT INTO performance (
                    id, kopis_id, title, genre, venue_name, poster_url,
                    starts_on, ends_on, seat_grade_parsed, seat_grade_prices,
                    created_at, updated_at)
                VALUES (
                    :id, :kopisId, :title, :genre, :venueName, NULL,
                    :startsOn, :endsOn, :parsed, :prices,
                    NOW(6), NOW(6))
                """)
                .param("id", id)
                .param("kopisId", "PF" + id)
                .param("title", title)
                .param("genre", genre)
                .param("venueName", venueName)
                .param("startsOn", startsOn)
                .param("endsOn", endsOn)
                .param("parsed", parsed)
                .param("prices", prices)
                .update();
    }

    private long insertSession(long performanceId, String startsAt) {
        jdbcClient.sql("""
                INSERT INTO performance_session (performance_id, starts_at, created_at)
                VALUES (:performanceId, :startsAt, NOW(6))
                """)
                .param("performanceId", performanceId)
                .param("startsAt", startsAt)
                .update();
        return jdbcClient.sql("SELECT LAST_INSERT_ID()")
                .query(Long.class)
                .single();
    }
}
