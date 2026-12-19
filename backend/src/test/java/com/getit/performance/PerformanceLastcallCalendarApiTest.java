package com.getit.performance;

import static org.hamcrest.Matchers.hasSize;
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

/** 달력 밀도 계약({@code PERF-LAST-007}). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PerformanceLastcallCalendarApiTest {

    private static final long SELLER = 60401L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @BeforeEach
    void setUp() {
        // 매물의 seller_id가 user를 참조한다(fk_listing_seller). Task 3의 목록 테스트와 같은
        // 시드가 필요하다 — 없으면 매물 삽입 자체가 FK 위반으로 죽어 엔드포인트를 시험하지 못한다.
        jdbcClient.sql("""
                INSERT INTO `user` (id,email,password_hash,nickname,review_score,created_at,updated_at)
                VALUES (:id,'lastcall-calendar-seller@example.test','test','달력판매자',4.80,NOW(6),NOW(6))
                """).param("id", SELLER).update();
    }

    @Test
    @DisplayName("PERF-LAST-007: 날짜별 회차 수를 세고 0건인 날짜는 생략하며 목록 행 수와 같다")
    void countsSessionsPerKstDateAndMatchesTheList() throws Exception {
        insertPerformance(3301, "달력 공연", "연극", "소극장");
        long oct05 = insertSession(3301, "2026-10-05 01:00:00");
        long oct07a = insertSession(3301, "2026-10-06 17:00:00");
        long oct07b = insertSession(3301, "2026-10-07 14:00:00");
        // 식별자를 받지 않는다 — 이 회차는 매물을 붙이지 않아 달력에서 빠지는 것이 확인
        // 대상이고, 응답에 등장하지 않으므로 단정에 쓸 자리가 없다.
        insertSession(3301, "2026-10-06 01:00:00");
        normal(9101, oct05);
        normal(9102, oct07a);
        normal(9103, oct07b);
        // 한 회차에 매물 둘. 이것이 COUNT(DISTINCT s.id) 회귀 가드를 실제로 잠근다 —
        // 회차당 매물이 1건뿐이면 "회차를 센다"와 "매물을 센다"가 같은 답을 내서,
        // 매물을 세는 쿼리로 되돌려도 테스트가 통과한다. PERF-LAST-007이 존재하는 이유가
        // 제목은 `3건`인데 카드는 두 장이던 결함의 재발 방지다.
        normal(9104, oct07b);

        mockMvc.perform(get("/api/performances/lastcall/calendar")
                        .param("from", "2026-10-01").param("to", "2026-10-31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.days", hasSize(2)))
                .andExpect(jsonPath("$.days[0].date").value("2026-10-05"))
                .andExpect(jsonPath("$.days[0].performanceCount").value(1))
                .andExpect(jsonPath("$.days[1].date").value("2026-10-07"))
                .andExpect(jsonPath("$.days[1].performanceCount").value(2));

        // 달력이 적은 2가 그 날짜 목록의 총 행 수와 같아야 한다.
        mockMvc.perform(get("/api/performances/lastcall")
                        .param("from", "2026-10-07").param("to", "2026-10-07"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)));
    }

    @Test
    @DisplayName("PERF-LAST-007: 범위 92일 초과·경계 누락은 422, cursor·limit은 400")
    void rejectsBadParameters() throws Exception {
        mockMvc.perform(get("/api/performances/lastcall/calendar").param("from", "2026-10-01"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/api/performances/lastcall/calendar").param("to", "2026-10-31"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/api/performances/lastcall/calendar")
                        .param("from", "2026-10-31").param("to", "2026-10-01"))
                .andExpect(status().isUnprocessableEntity());
        // 2026-10-01부터 92일은 2026-12-31이므로 경계가 통과하고 하루 더는 실패한다.
        mockMvc.perform(get("/api/performances/lastcall/calendar")
                        .param("from", "2026-10-01").param("to", "2026-12-31"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/performances/lastcall/calendar")
                        .param("from", "2026-10-01").param("to", "2027-01-01"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/api/performances/lastcall/calendar")
                        .param("from", "2026-10-01").param("to", "2026-10-31").param("limit", "20"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    private void insertPerformance(long id, String title, String genre, String venueName) {
        jdbcClient.sql("""
                INSERT INTO performance (
                    id, kopis_id, title, genre, venue_name, poster_url,
                    starts_on, ends_on, seat_grade_parsed, seat_grade_prices, created_at, updated_at)
                VALUES (:id, :kopisId, :title, :genre, :venueName, 'https://example.com/p.jpg',
                    '2026-10-01', '2026-11-30', FALSE, '{}', NOW(6), NOW(6))
                """)
                .param("id", id).param("kopisId", "PF" + id).param("title", title)
                .param("genre", genre).param("venueName", venueName).update();
    }

    /** {@code startsAt}은 UTC다. 2026-10-06 17:00 UTC는 KST로 2026-10-07 02:00이다. */
    private long insertSession(long performanceId, String startsAtUtc) {
        jdbcClient.sql("""
                INSERT INTO performance_session (performance_id, starts_at, created_at)
                VALUES (:performanceId, :startsAt, NOW(6))
                """)
                .param("performanceId", performanceId).param("startsAt", startsAtUtc).update();
        return jdbcClient.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    private void normal(long id, long session) {
        jdbcClient.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                  seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,
                  created_at,updated_at)
                VALUES (:id,:seller,:session,'NORMAL',2,'RESERVED','VIP',1,'A','12','[8,9]',TRUE,
                  '["PIN"]',30000,150000,FALSE,'AVAILABLE',0,NOW(6),NOW(6))
                """)
                .param("id", id).param("seller", SELLER).param("session", session).update();
    }
}
