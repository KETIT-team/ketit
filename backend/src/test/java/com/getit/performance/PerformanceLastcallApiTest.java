package com.getit.performance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.performance.dto.LastcallResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 임박 공연 목록 계약({@code PERF-LAST-001~006}). */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PerformanceLastcallApiTest {

    private static final long SELLER = 60301L;
    private static final long VIEWER = 60302L;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JdbcConnectionDetails connectionDetails;

    /**
     * 커서를 정규식으로 긁지 않는다. 필드가 없거나 순서가 바뀌면 {@code replaceAll}이 본문
     * 전체를 "커서"로 넘겨 다음 요청이 엉뚱한 이유로 실패한다. JSON으로 읽는 것이 이 리포의
     * 관용구다({@code SearchApiTest}).
     */
    @Autowired
    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        clean();
        // 매물의 seller_id가 user를 참조한다(fk_listing_seller). 브리프 원문은 이 시드를
        // 빠뜨렸는데, 없으면 매물 삽입 자체가 FK 위반으로 죽어 엔드포인트를 시험하지 못한다.
        jdbcClient.sql("""
                INSERT INTO `user` (id,email,password_hash,nickname,review_score,created_at,updated_at)
                VALUES (:id,'lastcall-seller@example.test','test','라스트콜판매자',4.80,NOW(6),NOW(6))
                """).param("id", SELLER).update();
        jdbcClient.sql("""
                INSERT INTO `user` (id,email,password_hash,nickname,review_score,created_at,updated_at)
                VALUES (:id,'lastcall-viewer@example.test','test','라스트콜조회자',0,NOW(6),NOW(6))
                """).param("id", VIEWER).update();
    }

    /**
     * 뒤에 매물을 남기지 않는다. 이 클래스는 컨텍스트를 공유하는 다른
     * {@code com.getit.performance} 클래스와 같은 DATABASE를 쓰는데,
     * {@code PerformanceCatalogApiTest}·{@code PerformanceDetailApiTest}의 {@code setUp}은
     * {@code DELETE FROM performance_session}을 조건 없이 돌리면서 매물은 자기 판매자 것만
     * (또는 아예) 지우지 않는다. 그래서 이 클래스가 **먼저** 돌면 그 두 클래스가
     * {@code fk_listing_session} 위반으로 통째로 실패한다.
     *
     * <p>평소에는 클래스가 알파벳 순으로 돌아 드러나지 않는다. 드러나는 경로는
     * Gradle이 <b>직전 실행에서 실패한 클래스를 다음 실행에서 먼저 돌리기</b> 때문이다 —
     * 이 클래스가 한 번 실패하면 다음 실행에서 무관한 16개가 연쇄로 터진다. Jenkins는
     * 재시도를 두지 않고 실패가 배포를 막으므로(루트 {@code CLAUDE.md}) 남의 브랜치에서
     * 터지면 원인을 찾기 어렵다.
     */
    @AfterEach
    void tearDown() {
        clean();
    }

    /**
     * {@code setUp}과 {@code tearDown}이 같은 메서드를 부른다. 삭제 순서가 두 곳에 있으면
     * 갈라지고, 이 순서는 FK를 거스르지 않는 유일한 순서다
     * ({@code listing_dutch} → {@code listing} → {@code performance_session} →
     * {@code performance} → {@code user}).
     */
    private void clean() {
        jdbcClient.sql("DELETE FROM listing_dutch").update();
        jdbcClient.sql("DELETE FROM listing").update();
        jdbcClient.sql("DELETE FROM performance_session").update();
        jdbcClient.sql("DELETE FROM performance_view WHERE user_id IN (:ids)")
                .param("ids", List.of(SELLER, VIEWER)).update();
        jdbcClient.sql("DELETE FROM performance").update();
        jdbcClient.sql("DELETE FROM `user` WHERE id IN (:ids)").param("ids", List.of(SELLER, VIEWER)).update();
    }

    @Test
    @DisplayName("PERF-LAST-001/007: JDBC 연결이 KST여도 회차의 UTC 저장값과 UTC 조회 경계가 일치한다")
    void lastcallUsesUtcAtTheJdbcBoundary() {
        insertPerformance(3228, "UTC 경계 공연", "뮤지컬", "블루스퀘어");
        long session = insertSession(3228, "2026-10-05 15:00:00.123456");
        normal(9001, session, 30000);
        var source = new DriverManagerDataSource(connectionDetails.getJdbcUrl()
                .replace("serverTimezone=UTC", "serverTimezone=Asia%2FSeoul"),
                connectionDetails.getUsername(), connectionDetails.getPassword());
        var repository = new LastcallRepository(JdbcClient.create(source));
        Instant start = Instant.parse("2026-10-05T15:00:00Z");

        var rows = repository.findSessions(start, start.plusSeconds(1), null, null, 2);

        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.sessionId()).isEqualTo(session);
            assertThat(row.startsAt()).isEqualTo(Instant.parse("2026-10-05T15:00:00.123456Z"));
        });
        assertThat(repository.countByKstDate(start, start.plusSeconds(1)))
                .containsExactly(new LastcallResponse.Day("2026-10-06", 1));
    }

    @Test
    @DisplayName("PERF-LAST-001: 회차시각 오름차순이고 가격은 순서에 영향을 주지 않으며 같은 시각은 식별자 순이다")
    void ordersBySessionStartNotPrice() throws Exception {
        insertPerformance(3228, "위켄드 (The Weeknd)", "대중음악", "고양종합운동장");
        insertPerformance(3229, "레미제라블", "뮤지컬", "블루스퀘어");
        // AC-PERF-LAST-001 문면: A(2026-10-07 14:00 KST) · B(2026-10-05 19:00 KST) ·
        // C(A와 같은 시각, A보다 큰 식별자). C를 다른 공연에 다는 이유는
        // ux_session_performance_starts (performance_id, starts_at)가 같은 공연의 같은
        // 시각 회차를 막기 때문이다. A를 먼저 넣으므로 C의 자동 증가 식별자가 더 크다.
        long expensiveLate = insertSession(3228, "2026-10-07 05:00:00");
        long cheapEarly = insertSession(3229, "2026-10-05 10:00:00");
        long sameTimeLaterId = insertSession(3229, "2026-10-07 05:00:00");
        normal(9001, expensiveLate, 97000);
        normal(9002, cheapEarly, 20000);
        normal(9016, sameTimeLaterId, 30000);

        mockMvc.perform(get("/api/performances/lastcall")
                        .param("from", "2026-10-01").param("to", "2026-10-31"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[0].sessionId").value(cheapEarly))
                .andExpect(jsonPath("$.items[1].sessionId").value(expensiveLate))
                .andExpect(jsonPath("$.items[2].sessionId").value(sameTimeLaterId))
                .andExpect(jsonPath("$.items[1].lowestNormalPrice").value(97000))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("PERF-LAST-002: 구매 가능 매물이 없는 회차는 빠진다")
    void dropsSessionsWithoutPurchasableListing() throws Exception {
        insertPerformance(3230, "빈 공연", "연극", "대학로극장");
        long withListing = insertSession(3230, "2026-10-05 10:00:00");
        long empty = insertSession(3230, "2026-10-06 10:00:00");
        long soldOut = insertSession(3230, "2026-10-07 10:00:00");
        normal(9003, withListing, 30000);
        normal(9004, soldOut, 30000);
        jdbcClient.sql("UPDATE listing SET status = 'SOLD' WHERE id = 9004").update();

        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].sessionId").value(withListing));
    }

    @Test
    @DisplayName("PERF-LAST-005: 회차별 집계는 NORMAL 최저가·더치 건수를 따로 센다")
    void rollsUpPerSession() throws Exception {
        insertPerformance(3231, "집계 공연", "뮤지컬", "예술의전당");
        long mixed = insertSession(3231, "2026-10-05 10:00:00");
        long dutchOnly = insertSession(3231, "2026-10-06 10:00:00");
        normal(9005, mixed, 40000);
        normal(9006, mixed, 55000);
        dutch(9007, mixed);
        dutch(9008, dutchOnly);

        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].listingCount").value(3))
                .andExpect(jsonPath("$.items[0].lowestNormalPrice").value(40000))
                .andExpect(jsonPath("$.items[0].dutchListingCount").value(1))
                .andExpect(jsonPath("$.items[1].listingCount").value(1))
                .andExpect(jsonPath("$.items[1].lowestNormalPrice").doesNotExist())
                .andExpect(jsonPath("$.items[1].dutchListingCount").value(1));
    }

    /**
     * 설계 §6이 "가장 위험한 지점"이라 부른 자리다. {@code LastcallRepository#rollupBySession}과
     * {@code SearchRepository#rollupByPerformance}는 {@code WHERE} 술어
     * ({@link com.getit.listing.ListingSql#AVAILABLE}) 한 줄만 공유하고 집계식 자체는 서로
     * 글자 단위 복사본이다 — 누가 한쪽만 고치면 달력·목록과 공연 카드가 조용히 갈라진다.
     *
     * <p>공연 단위 값을 {@code GET /api/performances}에서 읽는 이유는 그것이
     * {@code rollupByPerformance}를 직접 타는 공개 경로이기 때문이다.
     * {@code GET /api/performances/popular}도 같은 숫자를 싣지만 그쪽은
     * {@code PerformanceViewRepository}에 있는 또 다른 복사본을 탄다 — 여기서 잠그려는 것은
     * 라스트콜과 검색 술어의 정합이다.
     */
    @Test
    @DisplayName("PERF-LAST-005: 회차별 매물 수의 합이 공연 단위 집계와 같다")
    void perSessionCountsSumToThePerformanceCount() throws Exception {
        insertPerformance(3231, "집계 공연", "뮤지컬", "예술의전당");
        long mixed = insertSession(3231, "2026-10-05 10:00:00");
        long dutchOnly = insertSession(3231, "2026-10-06 10:00:00");
        normal(9005, mixed, 40000);
        normal(9006, mixed, 55000);
        dutch(9007, mixed);
        dutch(9008, dutchOnly);

        JsonNode sessions = mapper.readTree(mockMvc.perform(get("/api/performances/lastcall")
                        .param("from", "2026-10-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andReturn().getResponse().getContentAsString());
        long perSessionSum = 0;
        for (JsonNode item : sessions.path("items")) {
            perSessionSum += item.path("listingCount").asLong();
        }
        assertThat(perSessionSum).isEqualTo(4);

        // AC-PERF-LAST-005 문면: "A와 B의 매물 수 합 4는 공연 목록이 P에 싣는 매물 수와 같다".
        mockMvc.perform(get("/api/performances").param("hasAvailableListings", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(3231))
                .andExpect(jsonPath("$.items[0].availableListingCount").value(perSessionSum))
                .andExpect(jsonPath("$.items[0].lowestNormalPrice").value(40000))
                .andExpect(jsonPath("$.items[0].dutchListingCount").value(2));
    }

    @Test
    @DisplayName("PERF-LAST-006: 더치 현재가를 포함한 최저가와 최대 할인율을 싣는다")
    void carriesCurrentLowestPriceAndDiscount() throws Exception {
        insertPerformance(3232, "더치 공연", "대중음악", "올림픽홀");
        long mixed = insertSession(3232, "2026-10-05 10:00:00");
        long dutchOnly = insertSession(3232, "2026-10-05 11:00:00");
        // 더치: 시작가 50,000 · 51분 경과 · 10분마다 5,000 인하 → 현재가 25,000(정가 150,000 대비 83%)
        normal(9013, mixed, 40000);
        dutch(9009, mixed);
        dutch(9014, dutchOnly);

        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sessionId").value(mixed))
                .andExpect(jsonPath("$.items[0].lowestNormalPrice").value(40000))
                .andExpect(jsonPath("$.items[0].lowestUnitPrice").value(25000))
                .andExpect(jsonPath("$.items[0].maxDiscountRate").value(83))
                .andExpect(jsonPath("$.items[1].sessionId").value(dutchOnly))
                .andExpect(jsonPath("$.items[1].lowestNormalPrice").doesNotExist())
                .andExpect(jsonPath("$.items[1].lowestUnitPrice").value(25000));

        // 공연 목록도 같은 식으로 같은 값을 싣는다(PERF-BROWSE-001)
        mockMvc.perform(get("/api/performances").param("hasAvailableListings", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].lowestUnitPrice").value(25000));
    }

    @Test
    @DisplayName("PERF-LAST-006: 공연의 최근 24시간 조회 회원 수를 싣는다 — 한 회원은 몇 번을 봐도 1이다")
    void carriesViewerCountOfPerformance() throws Exception {
        insertPerformance(3234, "인기 공연", "대중음악", "올림픽홀");
        insertPerformance(3235, "조용한 공연", "연극", "소극장");
        long popular = insertSession(3234, "2026-10-05 10:00:00");
        long quiet = insertSession(3235, "2026-10-05 10:00:00");
        normal(9017, popular, 40000);
        normal(9018, quiet, 40000);
        view(SELLER, 3234, 1);
        view(SELLER, 3234, 3);
        view(VIEWER, 3234, 2);
        // 창 밖(25시간 전)의 조회는 세지 않는다
        view(VIEWER, 3235, 25);

        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].sessionId").value(popular))
                .andExpect(jsonPath("$.items[0].viewerCount").value(2))
                .andExpect(jsonPath("$.items[1].sessionId").value(quiet))
                .andExpect(jsonPath("$.items[1].viewerCount").value(0));
    }

    @Test
    @DisplayName("PERF-LAST-003: from만 주면 상한이 없고 당일 이미 지난 회차도 담는다")
    void treatsBoundariesAsKstDates() throws Exception {
        insertPerformance(3233, "경계 공연", "연극", "소극장");
        // 2026-10-07 02:00 KST = 2026-10-06 17:00 UTC
        long earlyKst = insertSession(3233, "2026-10-06 17:00:00");
        // 2026-10-07 23:00 KST = 2026-10-07 14:00 UTC
        long lateKst = insertSession(3233, "2026-10-07 14:00:00");
        long nextMonth = insertSession(3233, "2026-11-01 05:00:00");
        normal(9010, earlyKst, 10000);
        normal(9011, lateKst, 10000);
        normal(9012, nextMonth, 10000);

        mockMvc.perform(get("/api/performances/lastcall")
                        .param("from", "2026-10-07").param("to", "2026-10-07"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].sessionId").value(earlyKst))
                .andExpect(jsonPath("$.items[1].sessionId").value(lateKst));

        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-07"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.items[2].sessionId").value(nextMonth));
    }

    @Test
    @DisplayName("PERF-LAST-004: 같은 시각 사이에 커서 경계가 떨어져도 항목이 겹치거나 빠지지 않는다")
    void pagesWithKeysetCursor() throws Exception {
        insertPerformance(3234, "페이지 공연", "연극", "소극장");
        insertPerformance(3235, "같은 시각 공연", "연극", "대학로극장");
        // 세 회차의 시각을 모두 다르게 두면 커서 SQL의
        // `starts_at = :cursorStartsAt AND s.id > :cursorId` 분기가 한 번도 돌지 않는다.
        // 키셋 페이징이 행을 빠뜨리거나 중복시키는 유일한 지점이 거기라, 같은 시각 2건을
        // 넣고 limit=1로 그 둘 사이에 경계를 떨어뜨린다(설계 §10.1).
        long sameTimeFirst = insertSession(3234, "2026-10-05 10:00:00");
        long sameTimeSecond = insertSession(3235, "2026-10-05 10:00:00");
        long later = insertSession(3234, "2026-10-06 10:00:00");
        normal(9013, sameTimeFirst, 10000);
        normal(9014, sameTimeSecond, 10000);
        normal(9015, later, 10000);

        List<Long> seen = new ArrayList<>();
        String cursor = null;
        do {
            var request = get("/api/performances/lastcall")
                    .param("from", "2026-10-01").param("limit", "1");
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            JsonNode page = mapper.readTree(mockMvc.perform(request)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(1)))
                    .andReturn().getResponse().getContentAsString());
            seen.add(page.path("items").get(0).path("sessionId").asLong());
            cursor = page.path("nextCursor").isNull() ? null : page.path("nextCursor").asText();
            // hasNext와 nextCursor가 같은 말을 해야 한다 — 갈라지면 화면이 더보기 버튼을
            // 띄우고도 부를 커서가 없거나, 남은 페이지를 버린다.
            assertThat(page.path("hasNext").asBoolean()).isEqualTo(cursor != null);
            assertThat(seen).hasSizeLessThanOrEqualTo(3);
        } while (cursor != null);

        // 같은 시각 둘은 식별자 순, 그 뒤가 다음 시각이다. 중복도 누락도 없다.
        assertThat(seen).containsExactly(sameTimeFirst, sameTimeSecond, later);
    }

    @Test
    @DisplayName("PERF-LAST-004: limit 범위 위반과 날짜 오류는 422, 모르는 파라미터는 400")
    void rejectsBadParameters() throws Exception {
        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-01").param("limit", "0"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-01").param("limit", "101"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-01").param("limit", "a"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/api/performances/lastcall"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-13-01"))
                .andExpect(status().isUnprocessableEntity());
        // ISO 파서는 네 자리를 넘는 연도도 받는다. 거기에 하루를 더하면 넘쳐서 500이 났다.
        mockMvc.perform(get("/api/performances/lastcall")
                        .param("from", "2026-10-01").param("to", "+999999999-12-31"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/api/performances/lastcall")
                        .param("from", "2026-10-31").param("to", "2026-10-01"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-01").param("sort", "PRICE_ASC"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mockMvc.perform(get("/api/performances/lastcall").param("from", "2026-10-01").param("cursor", "!!!"))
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

    /** {@code startsAt}은 UTC다. KST 경계를 시험하려면 9시간을 직접 빼서 넣는다. */
    private long insertSession(long performanceId, String startsAtUtc) {
        jdbcClient.sql("""
                INSERT INTO performance_session (performance_id, starts_at, created_at)
                VALUES (:performanceId, :startsAt, NOW(6))
                """)
                .param("performanceId", performanceId).param("startsAt", startsAtUtc).update();
        return jdbcClient.sql("SELECT LAST_INSERT_ID()").query(Long.class).single();
    }

    private void normal(long id, long session, int price) {
        jdbcClient.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                  seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,
                  created_at,updated_at)
                VALUES (:id,:seller,:session,'NORMAL',2,'RESERVED','VIP',1,'A','12','[8,9]',TRUE,
                  '["PIN"]',:price,150000,FALSE,'AVAILABLE',0,NOW(6),NOW(6))
                """)
                .param("id", id).param("seller", SELLER).param("session", session).param("price", price).update();
    }

    private void dutch(long id, long session) {
        jdbcClient.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                  seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,
                  created_at,updated_at)
                VALUES (:id,:seller,:session,'DUTCH',2,'RESERVED','VIP',1,'A','12','[8,9]',TRUE,
                  '["PIN"]',NULL,150000,FALSE,'AVAILABLE',0,NOW(6),NOW(6))
                """)
                .param("id", id).param("seller", SELLER).param("session", session).update();
        jdbcClient.sql("""
                INSERT INTO listing_dutch VALUES (:id,50000,15000,5000,600,DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 51 MINUTE))
                """).param("id", id).update();
    }

    private void view(long userId, long performanceId, int hoursAgo) {
        jdbcClient.sql("""
                INSERT INTO performance_view (user_id, performance_id, viewed_at)
                VALUES (:userId, :performanceId, DATE_SUB(UTC_TIMESTAMP(6), INTERVAL :hours HOUR))
                """)
                .param("userId", userId).param("performanceId", performanceId).param("hours", hoursAgo).update();
    }
}
