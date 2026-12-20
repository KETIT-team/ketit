package com.getit.performance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.Role;
import com.getit.common.security.JwtTokenService;
import java.time.Instant;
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

/**
 * 조회 기록과 인기 목록의 계약. 정본은 `PERF-VIEW-001`·`002`·`003`과
 * docs/api/performance-catalog-api.md다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PerformanceViewApiTest {

    private static final long USER = 58001L;
    private static final long OTHER_USER = 58002L;
    /** 순위용 합성 조회자. 이 클래스 대역(58xxx) 안이라 다른 테스트의 회원과 부딪히지 않는다. */
    private static final long EXTRA_VIEWER_BASE = 58011L;
    private static final long WITH_LISTING = 58101L;
    private static final long SOLD_OUT = 58102L;
    private static final long MUSICAL = 58103L;
    private static final long PLAY = 58104L;
    private static final long CARD_NORMAL = 58105L;
    private static final long CARD_DUTCH_ONLY = 58106L;

    /**
     * 거래 가능한 회차의 시작 시각. 순위는 {@code s.starts_at > :now}인 매물만 센다(PERF-VIEW-002).
     * 날짜를 박아 두면 그날이 지나는 순간 회차가 "이미 시작한" 것이 되어 테스트가 깨진다 — 2026-12-01로
     * 박았던 값이 12월 들어 10건을 실패시켰다. 실행 시각 기준으로 잡는다.
     */
    private static final String FUTURE_SESSION = "UTC_TIMESTAMP(6) + INTERVAL 30 DAY";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcConnectionDetails connectionDetails;

    String authorization;

    @BeforeEach
    void fixtures() {
        // 이 테이블들은 다른 테스트와 공유한다. 우리가 넣은 것만 지우고, 회원은 있으면
        // 다시 쓴다 — 통째로 비우면 같은 컨테이너를 쓰는 다른 클래스의 픽스처를 깬다.
        // 회원 기준만으로는 부족하다. 순위 테스트가 만드는 합성 조회자(EXTRA_VIEWER_BASE~)의 행이
        // 남아 아래 공연 삭제가 FK로 막힌다. 이 클래스가 쓰는 공연 여섯 개 기준으로도 지운다.
        jdbc.sql("DELETE FROM performance_view WHERE user_id IN (:a, :b)")
                .param("a", USER).param("b", OTHER_USER).update();
        jdbc.sql("DELETE FROM performance_view WHERE performance_id IN (:a, :b, :c, :d, :e, :f)")
                .param("a", WITH_LISTING).param("b", SOLD_OUT).param("c", MUSICAL).param("d", PLAY)
                .param("e", CARD_NORMAL).param("f", CARD_DUTCH_ONLY).update();
        jdbc.sql("DELETE FROM `user` WHERE id BETWEEN :from AND :to")
                .param("from", EXTRA_VIEWER_BASE).param("to", EXTRA_VIEWER_BASE + 99).update();
        jdbc.sql("DELETE FROM listing_dutch WHERE listing_id IN (SELECT id FROM listing WHERE seller_id = :seller)")
                .param("seller", USER).update();
        jdbc.sql("DELETE FROM listing WHERE seller_id = :seller").param("seller", USER).update();
        jdbc.sql("DELETE FROM performance_session WHERE performance_id IN (:a, :b, :c, :d, :e, :f)")
                .param("a", WITH_LISTING).param("b", SOLD_OUT).param("c", MUSICAL).param("d", PLAY)
                .param("e", CARD_NORMAL).param("f", CARD_DUTCH_ONLY).update();
        jdbc.sql("DELETE FROM performance WHERE id IN (:a, :b, :c, :d, :e, :f)")
                .param("a", WITH_LISTING).param("b", SOLD_OUT).param("c", MUSICAL).param("d", PLAY)
                .param("e", CARD_NORMAL).param("f", CARD_DUTCH_ONLY).update();

        // 닉네임도 유니크다(`user.ux_user_nickname`). 고정 문자열을 쓰면 다른 테스트의
        // 회원과 부딪힌다 — 실제로 `구매자`로 한 번 실패했다.
        // 자식을 먼저 지웠으므로 회원도 지우고 새로 만든다. `INSERT IGNORE`로 두면 이메일
        // 유니크에 걸려 조용히 무시될 수 있고, 그때 FK가 깨진 채로 테스트가 실패한다(실제로
        // 그렇게 한 번 실패했다).
        jdbc.sql("DELETE FROM `user` WHERE id IN (:a, :b)").param("a", USER).param("b", OTHER_USER).update();
        authorization = "Bearer " + tokens.issueAccessToken(USER, Role.USER);
        for (long id : new long[] { USER, OTHER_USER }) {
            jdbc.sql("""
                            INSERT INTO `user`(id,email,password_hash,nickname,created_at,updated_at)
                            VALUES(:id,CONCAT('view',:id,'@example.test'),'x',CONCAT('조회',:id),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                            """).param("id", id).update();
        }
        insertPerformance(WITH_LISTING, 'A', "매물 있는 공연", "대중음악");
        insertPerformance(SOLD_OUT, 'B', "매물 없는 공연", "대중음악");
        // 매물은 한쪽 공연에만 둔다 — 인기 목록이 거래 가능한 공연만 담는지 보려는 것이다.
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (58201,:p," + FUTURE_SESSION + ",UTC_TIMESTAMP(6))")
                .param("p", WITH_LISTING).update();
        insertListing(58301, 58201, 40000);
        insertListing(58302, 58201, 52000);
    }

    @Test
    @DisplayName("PERF-VIEW-001/002: JDBC 연결이 KST여도 조회와 회차를 같은 UTC 경계로 거른다")
    void viewWindowsUseUtcAtTheJdbcBoundary() {
        jdbc.sql("UPDATE performance_session SET starts_at = '2026-10-05 13:00:00' WHERE id = 58201").update();
        jdbc.sql("""
                INSERT INTO performance_view (user_id, performance_id, viewed_at)
                VALUES (:recent, :performance, '2026-10-05 11:59:00'), (:old, :performance, '2026-10-05 10:59:00')
                """).param("recent", USER).param("old", OTHER_USER).param("performance", WITH_LISTING).update();
        var source = new DriverManagerDataSource(connectionDetails.getJdbcUrl()
                .replace("serverTimezone=UTC", "serverTimezone=Asia%2FSeoul"),
                connectionDetails.getUsername(), connectionDetails.getPassword());
        var repository = new PerformanceViewRepository(JdbcClient.create(source));
        Instant since = Instant.parse("2026-10-05T11:00:00Z");
        Instant now = Instant.parse("2026-10-05T12:00:00Z");

        assertThat(repository.viewedSince(USER, WITH_LISTING, since)).isTrue();
        assertThat(repository.viewedSince(OTHER_USER, WITH_LISTING, since)).isFalse();
        assertThat(repository.popular(since, now, 10, null)).singleElement().satisfies(row -> {
            assertThat(row.performanceId()).isEqualTo(WITH_LISTING);
            assertThat(row.viewerCount()).isEqualTo(1);
        });
        assertThat(repository.popularGenres(since, now))
                .containsExactly(new PerformanceViewRepository.GenreCount("대중음악", 1));
    }

    @Test
    @DisplayName("PERF-VIEW-001: 같은 회원·공연은 한 시간에 한 번만 센다")
    void countsOncePerHour() throws Exception {
        mvc.perform(post("/api/performances/{id}/views", WITH_LISTING).header("Authorization", authorization))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/performances/{id}/views", WITH_LISTING).header("Authorization", authorization))
                .andExpect(status().isNoContent());

        assertThat(count(WITH_LISTING)).isEqualTo(1);

        // 한 시간 창을 넘긴 기록은 새로 센다. 시각을 과거로 밀어 창 밖으로 보낸다.
        jdbc.sql("UPDATE performance_view SET viewed_at = viewed_at - INTERVAL 61 MINUTE").update();
        mvc.perform(post("/api/performances/{id}/views", WITH_LISTING).header("Authorization", authorization))
                .andExpect(status().isNoContent());
        assertThat(count(WITH_LISTING)).isEqualTo(2);
    }

    @Test
    @DisplayName("PERF-VIEW-001: 비로그인 조회는 기록하지 않는다")
    void anonymousIsNotRecorded() throws Exception {
        mvc.perform(post("/api/performances/{id}/views", WITH_LISTING))
                .andExpect(status().isUnauthorized());
        assertThat(count(WITH_LISTING)).isZero();
    }

    @Test
    @DisplayName("없는 공연의 조회는 404다 — 소유 개념이 없는 공개 리소스다")
    void unknownPerformanceIs404() throws Exception {
        mvc.perform(post("/api/performances/{id}/views", 999_999).header("Authorization", authorization))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PERFORMANCE_NOT_FOUND"));
    }

    @Test
    @DisplayName("PERF-VIEW-002: 조회한 회원 수 순으로 정렬하고 거래 가능한 매물이 없는 공연은 빼며 창 길이를 알려준다")
    void ranksByViewsAndSkipsUnbuyable() throws Exception {
        // 매물 없는 공연에 조회를 더 몰아준다 — 조회 수가 많아도 빠져야 한다.
        recordView(USER, SOLD_OUT);
        recordView(OTHER_USER, SOLD_OUT);
        recordView(USER, WITH_LISTING);

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.windowHours").value(24))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].performanceId").value(WITH_LISTING))
                .andExpect(jsonPath("$.items[0].viewerCount").value(1))
                .andExpect(jsonPath("$.items[0].listingCount").value(2))
                // 최저 유효단가다. 두 매물 중 싼 쪽이다.
                .andExpect(jsonPath("$.items[0].lowestUnitPrice").value(40000));
    }

    @Test
    @DisplayName("PERF-VIEW-002: 한 회원이 여러 번 봐도 1로 센다 — 혼자서 순위를 올릴 수 없다")
    void countsViewersNotViews() throws Exception {
        // 한 시간 창(PERF-VIEW-001)만으로는 한 회원이 하루에 24행까지 만들 수 있다. 회원이 적을 때
        // 그 한 사람이 순위를 통째로 뒤집었다. 행이 아니라 사람을 센다.
        recordView(USER, WITH_LISTING);
        recordView(USER, WITH_LISTING);
        recordView(USER, WITH_LISTING);

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].viewerCount").value(1));

        // 다른 회원이 한 번 보면 2가 된다.
        recordView(OTHER_USER, WITH_LISTING);
        mvc.perform(get("/api/performances/popular"))
                .andExpect(jsonPath("$.items[0].viewerCount").value(2));
    }

    @Test
    @DisplayName("PERF-VIEW-002: 회차가 이미 시작한 매물은 스케줄러를 기다리지 않고 바로 뺀다")
    void excludesListingsWhoseSessionAlreadyStarted() throws Exception {
        recordView(USER, WITH_LISTING);
        mvc.perform(get("/api/performances/popular")).andExpect(jsonPath("$.items", hasSize(1)));

        // 회차를 과거로 돌린다. LIST-STATE-008의 스케줄러는 60초 주기라 아직 deleted_at을 채우지
        // 않은 상태다 — 그래도 "지금 거래 가능한 매물"이 아니므로 순위에서 빠져야 한다.
        jdbc.sql("UPDATE performance_session SET starts_at = '2020-01-01 10:00:00' WHERE performance_id = :p")
                .param("p", WITH_LISTING).update();

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    @DisplayName("PERF-VIEW-006: 장르 목록은 순위와 같은 자격 조건을 쓴다 — 누를 수 있는 탭엔 결과가 있다")
    void popularGenresMatchTheRankingItself() throws Exception {
        // 매물은 있지만 아무도 보지 않은 공연(SOLD_OUT은 매물이 없고, MUSICAL은 조회가 없다)은
        // 장르 목록에도 없어야 한다. 예전에는 탭이 PERF-BROWSE-003(거래 가능한 매물이 있는 공연
        // 수)으로 만들어져, 매물만 있고 24시간 안에 아무도 보지 않은 장르가 늘 빈 결과를 냈다.
        long musical = performanceWithListing(MUSICAL, 'c', 58203, 58303, "뮤지컬", 20000);
        performanceWithListing(PLAY, 'd', 58204, 58304, "연극", 30000);
        recordView(USER, musical);

        mvc.perform(get("/api/performances/popular/genres"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].genre").value("뮤지컬"))
                .andExpect(jsonPath("$.items[0].performanceCount").value(1));

        // 목록에 있는 장르를 그대로 순위에 넣으면 비어 있지 않다.
        mvc.perform(get("/api/performances/popular").param("genre", "뮤지컬"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    @DisplayName("PERF-VIEW-006: 회차가 지난 매물뿐인 공연은 장르 목록에도 없다")
    void popularGenresDropPastSessionsToo() throws Exception {
        recordView(USER, WITH_LISTING);
        mvc.perform(get("/api/performances/popular/genres")).andExpect(jsonPath("$.items", hasSize(1)));

        jdbc.sql("UPDATE performance_session SET starts_at = '2020-01-01 10:00:00' WHERE performance_id = :p")
                .param("p", WITH_LISTING).update();

        mvc.perform(get("/api/performances/popular/genres"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    @DisplayName("PERF-VIEW-002: 24시간 창 밖의 조회는 세지 않는다")
    void ignoresViewsOutsideWindow() throws Exception {
        recordView(USER, WITH_LISTING);
        jdbc.sql("UPDATE performance_view SET viewed_at = viewed_at - INTERVAL 25 HOUR").update();

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    /**
     * 창 경계가 9시간 어긋나지 않는지 본다. {@code viewed_at}·{@code starts_at}은 UTC 벽시계로
     * 저장되는데, 바인딩이 JVM 시간대(KST) 벽시계로 들어가면 24시간 창이 15시간으로 줄고 "지금"이
     * 9시간 앞서 간다. 25시간 전 조회만 보는 테스트는 그 어긋남을 잡지 못한다(둘 다 창 밖이다).
     */
    @Test
    @DisplayName("PERF-VIEW-002: 20시간 전 조회는 24시간 창 안이다")
    void countsViewsInsideWindowNearItsEdge() throws Exception {
        recordView(USER, WITH_LISTING);
        jdbc.sql("UPDATE performance_view SET viewed_at = viewed_at - INTERVAL 20 HOUR").update();

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].viewerCount").value(1));
        mvc.perform(get("/api/performances/popular/genres"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    @DisplayName("PERF-VIEW-002: 두 시간 뒤 시작하는 회차의 매물은 아직 거래 가능하다")
    void keepsListingsOfSessionsStartingSoon() throws Exception {
        recordView(USER, WITH_LISTING);
        jdbc.sql("UPDATE performance_session SET starts_at = UTC_TIMESTAMP(6) + INTERVAL 2 HOUR WHERE performance_id = :p")
                .param("p", WITH_LISTING).update();

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    @DisplayName("PERF-VIEW-001: 30분 전 조회가 있으면 새로 세지 않는다")
    void dedupWindowIsOneHourNotNine() throws Exception {
        recordView(USER, WITH_LISTING);
        jdbc.sql("UPDATE performance_view SET viewed_at = viewed_at - INTERVAL 30 MINUTE").update();

        mvc.perform(post("/api/performances/{id}/views", WITH_LISTING).header("Authorization", authorization))
                .andExpect(status().isNoContent());
        assertThat(count(WITH_LISTING)).isEqualTo(1);
    }

    @Test
    @DisplayName("limit은 1 이상 20 이하다")
    void limitIsBounded() throws Exception {
        mvc.perform(get("/api/performances/popular").param("limit", "21"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/performances/popular").param("limit", "0"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("스키마에 없는 쿼리 파라미터는 400이다")
    void unknownParameterIs400() throws Exception {
        mvc.perform(get("/api/performances/popular").param("window", "48"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("PERF-VIEW-005: 인기 목록은 장르로 거른다")
    void popularFiltersByGenre() throws Exception {
        long musical = performanceWithListing(MUSICAL, 'C', 58202, 58303, "뮤지컬");
        long play = performanceWithListing(PLAY, 'D', 58203, 58304, "연극");
        recordViewers(musical, 3);
        recordViewers(play, 9);

        mvc.perform(get("/api/performances/popular").param("genre", "뮤지컬"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].performanceId").value(musical));
    }

    @Test
    @DisplayName("PERF-VIEW-002·005: 개수 제한은 거래 가능 여부와 장르를 거른 뒤에 건다")
    void limitAppliesAfterEligibilityAndGenre() throws Exception {
        long musical = performanceWithListing(MUSICAL, 'C', 58202, 58303, "뮤지컬");
        long play = performanceWithListing(PLAY, 'D', 58203, 58304, "연극");
        recordViewers(SOLD_OUT, 9);
        recordViewers(play, 5);
        recordViewers(musical, 3);

        // 조회가 가장 많은 공연은 매물이 없다. 먼저 자르면 빈 목록이 나온다.
        mvc.perform(get("/api/performances/popular").param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].performanceId").value(play));
        mvc.perform(get("/api/performances/popular").param("limit", "1").param("genre", "뮤지컬"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].performanceId").value(musical));
    }

    @Test
    @DisplayName("PERF-VIEW-002: 조회한 회원 수가 같으면 공연 번호순이고 매물 집계는 공연마다 따로다")
    void tiesAreOrderedByIdWithTheirOwnListingSummary() throws Exception {
        long dutch = performanceWithDutchListing(CARD_DUTCH_ONLY, 'F', 58206, 58307, "연극");
        long musical = performanceWithListing(MUSICAL, 'C', 58202, 58303, "뮤지컬", 25000);
        // 이미 시작한 회차의 매물은 순위에 오른 공연의 건수와 최저가에도 들어가지 않는다.
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (58208,:p,'2020-01-01 10:00:00',UTC_TIMESTAMP(6))")
                .param("p", musical).update();
        insertListing(58308, 58208, 1000);
        recordViewers(dutch, 2);
        recordViewers(musical, 2);
        recordViewers(WITH_LISTING, 2);

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].performanceId").value(org.hamcrest.Matchers.contains(
                        (int) WITH_LISTING, (int) musical, (int) dutch)))
                .andExpect(jsonPath("$.items[*].listingCount").value(org.hamcrest.Matchers.contains(2, 1, 1)))
                .andExpect(jsonPath("$.items[*].dutchListingCount").value(org.hamcrest.Matchers.contains(0, 0, 1)))
                .andExpect(jsonPath("$.items[*].lowestUnitPrice").value(org.hamcrest.Matchers.contains(40000, 25000, 30000)));
    }

    @Test
    @DisplayName("PERF-VIEW-005: 없는 장르는 빈 목록이다")
    void unknownGenreIsEmpty() throws Exception {
        mvc.perform(get("/api/performances/popular").param("genre", "없는장르"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    @DisplayName("PERF-VIEW-005: 장르를 주지 않으면 기존과 같다")
    void popularWithoutGenreIsUnfiltered() throws Exception {
        long musical = performanceWithListing(MUSICAL, 'C', 58202, 58303, "뮤지컬");
        long play = performanceWithListing(PLAY, 'D', 58203, 58304, "연극");
        recordViewers(musical, 3);
        recordViewers(play, 9);

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].performanceId").value(play));
    }

    @Test
    @DisplayName("인기 목록은 카드가 쓸 필드를 담는다")
    void popularCarriesCardFields() throws Exception {
        long id = performanceWithListing(CARD_NORMAL, 'E', 58204, 58305, "뮤지컬", 34000);
        recordView(USER, id);

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].startsOn").isNotEmpty())
                .andExpect(jsonPath("$.items[0].endsOn").isNotEmpty())
                .andExpect(jsonPath("$.items[0].dutchListingCount").value(0))
                .andExpect(jsonPath("$.items[0].lowestNormalPrice").value(34000));
    }

    @Test
    @DisplayName("NORMAL 매물이 없으면 lowestNormalPrice는 null이다")
    void lowestNormalPriceIsNullWithoutNormalListing() throws Exception {
        long id = performanceWithDutchListing(CARD_DUTCH_ONLY, 'F', 58205, 58306, "연극");
        recordView(USER, id);

        mvc.perform(get("/api/performances/popular"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].lowestNormalPrice").doesNotExist())
                .andExpect(jsonPath("$.items[0].dutchListingCount").value(1));
    }

    private int count(long performanceId) {
        return jdbc.sql("SELECT COUNT(*) FROM performance_view WHERE performance_id = :id")
                .param("id", performanceId).query(Integer.class).single();
    }

    private void recordView(long userId, long performanceId) {
        jdbc.sql("INSERT INTO performance_view(user_id,performance_id,viewed_at) VALUES(:u,:p,UTC_TIMESTAMP(6))")
                .param("u", userId).param("p", performanceId).update();
    }

    private void insertPerformance(long id, char suffix, String title, String genre) {
        jdbc.sql("""
                        INSERT INTO performance(id,kopis_id,title,genre,venue_name,starts_on,ends_on,created_at,updated_at)
                        VALUES(:id,CONCAT('VIEW58',:suffix),:title,:genre,'공연장','2099-12-01','2099-12-31',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                        """).param("id", id).param("suffix", String.valueOf(suffix)).param("title", title)
                .param("genre", genre).update();
    }

    /** 뮤지컬·연극 공연은 회차·매물까지 함께 만든다 — 장르 필터 테스트 전용. */
    private long performanceWithListing(long id, char suffix, long sessionId, long listingId, String genre) {
        return performanceWithListing(id, suffix, sessionId, listingId, genre, 30000);
    }

    private long performanceWithListing(long id, char suffix, long sessionId, long listingId, String genre,
            int price) {
        insertPerformance(id, suffix, genre + " 공연", genre);
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (:s,:p," + FUTURE_SESSION + ",UTC_TIMESTAMP(6))")
                .param("s", sessionId).param("p", id).update();
        insertListing(listingId, sessionId, price);
        return id;
    }

    /** NORMAL 매물 없이 DUTCH 매물만 있는 공연 — {@code lowestNormalPrice} null 검증 전용. */
    private long performanceWithDutchListing(long id, char suffix, long sessionId, long listingId, String genre) {
        insertPerformance(id, suffix, genre + " 공연", genre);
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (:s,:p," + FUTURE_SESSION + ",UTC_TIMESTAMP(6))")
                .param("s", sessionId).param("p", id).update();
        insertListing(listingId, sessionId, 30000);
        jdbc.sql("UPDATE listing SET type = 'DUTCH', price = NULL WHERE id = :id").param("id", listingId).update();
        jdbc.sql("""
                        INSERT INTO listing_dutch(listing_id,start_price,floor_price,step_amount,step_interval_sec,started_at)
                        VALUES (:id,30000,10000,1000,600,UTC_TIMESTAMP(6))
                        """).param("id", listingId).update();
        return id;
    }

    /**
     * 서로 다른 회원 {@code viewers}명이 한 번씩 본 것으로 기록한다. 순위가 조회 횟수가 아니라
     * 조회한 <b>회원 수</b>를 세므로({@code PERF-VIEW-002}) 한 회원의 반복 조회로는 순위를 만들 수 없다.
     */
    private void recordViewers(long performanceId, int viewers) {
        for (int i = 0; i < viewers; i++) {
            long userId = EXTRA_VIEWER_BASE + i;
            jdbc.sql("INSERT IGNORE INTO `user`(id,email,password_hash,nickname,created_at,updated_at) "
                            + "VALUES(:id,:email,'x',:nick,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))")
                    .param("id", userId).param("email", "viewer" + userId + "@example.test")
                    .param("nick", "조회자" + userId).update();
            recordView(userId, performanceId);
        }
    }

    private void insertListing(long id, long sessionId, int price) {
        jdbc.sql("""
                        INSERT INTO listing(id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                          seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                        VALUES(:id,:seller,:session,'NORMAL',2,'RESERVED','R',1,'A','12','[8,9]',TRUE,
                          '["PIN"]',:price,100000,FALSE,'AVAILABLE',0,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                        """).param("id", id).param("seller", USER).param("session", sessionId).param("price", price).update();
    }
}
