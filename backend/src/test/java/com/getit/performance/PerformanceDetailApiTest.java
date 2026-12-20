package com.getit.performance;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * {@code GET /api/performances/{performanceId}}의 계약.
 * 정본은 docs/api/performance-catalog-api.md §2다.
 *
 * <p>세 영역이 각자 첫 엔드포인트를 만들 때 참고할 <b>수직 본보기</b>다. 엔터티부터 응답까지
 * 한 줄을 관통하며, 실제 MySQL(Testcontainers)에 붙어 JSON 컬럼과 날짜 직렬화까지 확인한다.
 *
 * <p>씨앗 데이터를 {@link JdbcClient}로 넣는 이유는 이 영역의 쓰기 주체가 KOPIS 적재 배치이고
 * 아직 그 배치가 없기 때문이다. 배치가 생기면 그쪽 API로 바꾼다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PerformanceDetailApiTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @BeforeEach
    void setUp() {
        jdbcClient.sql("DELETE FROM performance_session").update();
        jdbcClient.sql("DELETE FROM performance").update();
    }

    @Test
    @DisplayName("적재된 공연의 상세를 명세된 형태로 돌려준다")
    void returnsDetail() throws Exception {
        insertPerformance(101, "레미제라블 내한공연", "뮤지컬", "블루스퀘어 신한카드홀",
                1766, true, "{\"VIP\": 132000, \"R\": 110000, \"S\": 88000}");
        insertSession(101, "2026-09-10 19:00:00");
        insertSession(101, "2026-09-11 19:00:00");
        insertSession(101, "2026-09-12 19:00:00");

        mockMvc.perform(get("/api/performances/101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(101))
                .andExpect(jsonPath("$.title").value("레미제라블 내한공연"))
                .andExpect(jsonPath("$.genre").value("뮤지컬"))
                .andExpect(jsonPath("$.venueName").value("블루스퀘어 신한카드홀"))
                .andExpect(jsonPath("$.startsOn").value("2026-09-01"))
                .andExpect(jsonPath("$.endsOn").value("2026-09-30"))
                .andExpect(jsonPath("$.seatScale").value(1766))
                .andExpect(jsonPath("$.seatGradeParsed").value(true))
                .andExpect(jsonPath("$.seatGradePrices.VIP").value(132000))
                .andExpect(jsonPath("$.seatGradePrices.S").value(88000))
                .andExpect(jsonPath("$.sessionCount").value(3));
    }

    @Test
    @DisplayName("파싱에 실패한 공연은 등급 정가가 빈 객체다")
    void unparsedSeatGrades() throws Exception {
        insertPerformance(103, "파싱 실패 공연", "연극", "대학로극장", null, false, "{}");

        mockMvc.perform(get("/api/performances/103"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seatGradeParsed").value(false))
                // null이 아니라 빈 객체다. 클라이언트가 분기를 하나 더 갖지 않게 한다.
                .andExpect(jsonPath("$.seatGradePrices").isMap())
                .andExpect(jsonPath("$.seatGradePrices").isEmpty());
    }

    @Test
    @DisplayName("KOPIS가 객석수를 주지 않았으면 seatScale은 null이다")
    void nullSeatScale() throws Exception {
        insertPerformance(104, "객석수 없는 공연", null, null, null, false, "{}");

        mockMvc.perform(get("/api/performances/104"))
                .andExpect(status().isOk())
                // 필드 자체는 존재하고 값만 null이다 — 명세가 "값이 없으면 null"이라고 적는다.
                // 키를 통째로 빼면 클라이언트가 "없음"과 "모름"을 구분할 수 없다.
                .andExpect(jsonPath("$.seatScale").value(nullValue()));
    }

    @Test
    @DisplayName("아무도 팔지 않은 공연의 회차 수는 0이다")
    void zeroSessions() throws Exception {
        insertPerformance(105, "회차 없는 공연", null, null, null, false, "{}");

        mockMvc.perform(get("/api/performances/105"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionCount").value(0));
    }

    @Test
    @DisplayName("KOPIS 멱등 키는 응답에 나가지 않는다")
    void kopisIdIsNotExposed() throws Exception {
        insertPerformance(106, "비노출 확인", null, null, null, false, "{}");

        mockMvc.perform(get("/api/performances/106"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kopisId").doesNotExist())
                .andExpect(jsonPath("$.lastSyncedAt").doesNotExist())
                .andExpect(jsonPath("$.createdAt").doesNotExist());
    }

    @Test
    @DisplayName("없는 공연은 404 PERFORMANCE_NOT_FOUND")
    void notFound() throws Exception {
        mockMvc.perform(get("/api/performances/999999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PERFORMANCE_NOT_FOUND"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    @DisplayName("정수가 아닌 식별자는 404가 아니라 400 MALFORMED_REQUEST")
    void malformedId() throws Exception {
        mockMvc.perform(get("/api/performances/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    // ---- 씨앗 데이터 ------------------------------------------------------

    private void insertPerformance(
            long id, String title, String genre, String venueName,
            Integer seatScale, boolean parsed, String seatGradePricesJson) {

        jdbcClient.sql("""
                INSERT INTO performance (
                    id, kopis_id, title, genre, venue_name, poster_url,
                    starts_on, ends_on, seat_scale, seat_grade_parsed, seat_grade_prices,
                    created_at, updated_at)
                VALUES (
                    :id, :kopisId, :title, :genre, :venueName, NULL,
                    '2026-09-01', '2026-09-30', :seatScale, :parsed, :prices,
                    NOW(6), NOW(6))
                """)
                .param("id", id)
                .param("kopisId", "PF" + id)
                .param("title", title)
                .param("genre", genre)
                .param("venueName", venueName)
                .param("seatScale", seatScale)
                .param("parsed", parsed)
                .param("prices", seatGradePricesJson)
                .update();
    }

    private void insertSession(long performanceId, String startsAt) {
        jdbcClient.sql("""
                INSERT INTO performance_session (performance_id, starts_at, created_at)
                VALUES (:performanceId, :startsAt, NOW(6))
                """)
                .param("performanceId", performanceId)
                .param("startsAt", startsAt)
                .update();
    }
}
