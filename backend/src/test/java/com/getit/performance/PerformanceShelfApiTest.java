package com.getit.performance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.common.time.Utc;
import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 최근 본 공연과 찜의 계약. 정본은 `PERF-VIEW-004`·`PERF-VIEW-007`·`PERF-VIEW-008`·`PERF-WISH-001~004`와
 * docs/api/performance-catalog-api.md다.
 *
 * <p>픽스처는 {@link PerformanceViewApiTest}와 같은 규칙이다 — 공유 테이블에서 <b>우리가
 * 넣은 것만</b> 지운다. 통째로 비우면 같은 컨테이너를 쓰는 다른 클래스의 픽스처를 깬다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PerformanceShelfApiTest {

    private static final long USER = 59001L;
    private static final long OTHER_USER = 59002L;
    /** 거래 가능한 매물 2건(40,000 / 52,000)과 더치 1건이 붙는 공연. */
    private static final long WITH_LISTING = 59101L;
    /** 매물이 하나도 없는 공연. 찜 목록에는 남고 인기 목록에는 빠진다. */
    private static final long SOLD_OUT = 59102L;
    /** 공연 기간이 이미 끝난 공연. 찜 목록에서만 빠지고 행은 남는다(PERF-WISH-003). */
    private static final long ENDED = 59103L;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired JwtTokenService tokens;
    @Autowired PlatformTransactionManager transactionManager;

    String authorization;

    @BeforeEach
    void fixtures() {
        jdbc.sql("DELETE FROM performance_view_hide WHERE user_id IN (:a, :b)")
                .param("a", USER).param("b", OTHER_USER).update();
        jdbc.sql("DELETE FROM performance_wish WHERE user_id IN (:a, :b)")
                .param("a", USER).param("b", OTHER_USER).update();
        jdbc.sql("DELETE FROM performance_view WHERE user_id IN (:a, :b)")
                .param("a", USER).param("b", OTHER_USER).update();
        jdbc.sql("DELETE FROM listing_dutch WHERE listing_id IN (SELECT id FROM listing WHERE seller_id = :seller)")
                .param("seller", USER).update();
        jdbc.sql("DELETE FROM listing WHERE seller_id = :seller").param("seller", USER).update();
        jdbc.sql("DELETE FROM performance_session WHERE performance_id IN (:a, :b, :c)")
                .param("a", WITH_LISTING).param("b", SOLD_OUT).param("c", ENDED).update();
        jdbc.sql("DELETE FROM performance WHERE id IN (:a, :b, :c)")
                .param("a", WITH_LISTING).param("b", SOLD_OUT).param("c", ENDED).update();
        jdbc.sql("DELETE FROM `user` WHERE id IN (:a, :b)").param("a", USER).param("b", OTHER_USER).update();

        authorization = "Bearer " + tokens.issueAccessToken(USER, Role.USER);
        for (long id : new long[] { USER, OTHER_USER }) {
            jdbc.sql("""
                            INSERT INTO `user`(id,email,password_hash,nickname,created_at,updated_at)
                            VALUES(:id,CONCAT('shelf',:id,'@example.test'),'x',CONCAT('선반',:id),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                            """).param("id", id).update();
        }
        insertPerformance(WITH_LISTING, 'A', "매물 있는 공연", "2099-12-01", "2099-12-31");
        insertPerformance(SOLD_OUT, 'B', "매물 없는 공연", "2099-12-01", "2099-12-31");
        insertPerformance(ENDED, 'C', "끝난 공연", "2026-01-01", "2026-01-31");

        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (59201,:p,'2099-12-01 10:00:00',UTC_TIMESTAMP(6))")
                .param("p", WITH_LISTING).update();
        insertListing(59301, 59201, 40000, "NORMAL");
        insertListing(59302, 59201, 52000, "NORMAL");
        // 더치는 금액이 아니라 건수로만 실린다(PERF-BROWSE-001). 최저가 판정에서 빠지는지 본다.
        insertListing(59303, 59201, 0, "DUTCH");
        jdbc.sql("""
                        INSERT INTO listing_dutch(listing_id,start_price,floor_price,step_amount,step_interval_sec,started_at)
                        VALUES(59303,90000,30000,1000,3600,UTC_TIMESTAMP(6))
                        """).update();
    }

    @Test
    @DisplayName("PERF-VIEW-004: 최근 본 공연은 공연당 한 줄이고 최근 순이며 남의 조회는 담기지 않는다")
    void recentlyViewedFoldsPerPerformance() throws Exception {
        // 같은 공연을 두 번 봤다(한 시간 창 때문에 행이 둘일 수 있다). 목록은 한 줄이어야 한다.
        recordView(USER, SOLD_OUT, 90);
        recordView(USER, WITH_LISTING, 60);
        recordView(USER, SOLD_OUT, 10);
        recordView(OTHER_USER, ENDED, 5);

        mvc.perform(get("/api/performances/viewed").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                // 가장 최근에 본 것이 먼저다 — SOLD_OUT의 최근 조회가 10분 전이다.
                .andExpect(jsonPath("$.items[0].id").value(SOLD_OUT))
                .andExpect(jsonPath("$.items[1].id").value(WITH_LISTING))
                // 집계 필드 이름과 값이 공연 목록과 같다(PERF-BROWSE-001).
                .andExpect(jsonPath("$.items[1].availableListingCount").value(3))
                .andExpect(jsonPath("$.items[1].lowestNormalPrice").value(40000))
                .andExpect(jsonPath("$.items[1].dutchListingCount").value(1))
                .andExpect(jsonPath("$.items[0].availableListingCount").value(0))
                .andExpect(jsonPath("$.items[0].lowestNormalPrice").value(nullValue()))
                .andExpect(jsonPath("$.items[0].wished").value(false));
    }

    @Test
    @DisplayName("PERF-VIEW-004: viewedAt은 저장된 UTC 시각 그대로다")
    void recentlyViewedKeepsUtcInstant() throws Exception {
        jdbc.sql("INSERT INTO performance_view(user_id,performance_id,viewed_at) VALUES(:u,:p,'2026-09-20 03:00:00')")
                .param("u", USER).param("p", WITH_LISTING).update();

        mvc.perform(get("/api/performances/viewed").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].viewedAt").value("2026-09-20T03:00:00Z"));
    }

    @Test
    @DisplayName("PERF-VIEW-004: 최근 본 목록의 하트 상태는 찜 여부를 따른다")
    void recentlyViewedCarriesWishState() throws Exception {
        recordView(USER, WITH_LISTING, 10);
        mvc.perform(put("/api/performances/{id}/wish", WITH_LISTING).header("Authorization", authorization))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/performances/viewed").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].wished").value(true));
    }

    @Test
    @DisplayName("PERF-VIEW-007: 최근 본 공연은 커서로 끝까지 이어지고 같은 시각은 공연 id로 가른다")
    void recentlyViewedPagesWithCursor() throws Exception {
        // SOLD_OUT은 두 번 봤다. 최근 시각(05:00)으로 첫 페이지에 나오고, 옛 시각(01:00)으로
        // 뒤 페이지에 다시 나오면 안 된다 — 커서 조건이 접은 뒤의 값에 걸려야 한다.
        insertView(USER, SOLD_OUT, "2026-09-20 05:00:00.000000");
        insertView(USER, SOLD_OUT, "2026-09-20 01:00:00.000000");
        // 같은 마이크로초에 본 두 공연. 순서는 공연 id 내림차순이고 커서가 그 경계를 지나야 한다.
        insertView(USER, WITH_LISTING, "2026-09-20 03:00:00.123456");
        insertView(USER, ENDED, "2026-09-20 03:00:00.123456");

        String first = mvc.perform(get("/api/performances/viewed").param("limit", "1").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(SOLD_OUT))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();

        String second = mvc.perform(get("/api/performances/viewed").param("limit", "1")
                        .param("cursor", nextCursor(first)).header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(ENDED))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();

        mvc.perform(get("/api/performances/viewed").param("limit", "1")
                        .param("cursor", nextCursor(second)).header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(WITH_LISTING))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));

        // cursor 없이 부르면 예전과 같은 첫 페이지다 — 기존 클라이언트가 그대로 동작한다.
        mvc.perform(get("/api/performances/viewed").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(3)))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    @DisplayName("PERF-VIEW-008: 하나를 지우면 목록에서만 빠지고 조회 기록은 그대로이며 몇 번 지워도 성공이다")
    void hidesOneViewedPerformance() throws Exception {
        recordView(USER, WITH_LISTING, 30);
        recordView(USER, SOLD_OUT, 10);
        int before = viewCount(USER);

        for (int i = 0; i < 2; i++) {
            mvc.perform(delete("/api/performances/viewed/{id}", SOLD_OUT).header("Authorization", authorization))
                    .andExpect(status().isNoContent());
        }
        // 본 적 없는 공연·없는 공연도 204다 — 목록에 없다는 결과가 요청과 같다.
        mvc.perform(delete("/api/performances/viewed/{id}", ENDED).header("Authorization", authorization))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/performances/viewed/{id}", 999_999).header("Authorization", authorization))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/performances/viewed").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(WITH_LISTING));
        assertThat(viewCount(USER)).isEqualTo(before);
        assertThat(hideCount(USER)).isEqualTo(1);
    }

    @Test
    @DisplayName("PERF-VIEW-008: 전체를 지워도 조회 기록과 인기 순위는 그대로이고 남의 목록은 건드리지 않는다")
    void hidesAllViewedWithoutTouchingRanking() throws Exception {
        recordView(USER, WITH_LISTING, 30);
        recordView(USER, WITH_LISTING, 90);
        recordView(USER, SOLD_OUT, 10);
        recordView(OTHER_USER, WITH_LISTING, 5);
        int before = viewCount(USER);
        String popularBefore = popular();

        mvc.perform(delete("/api/performances/viewed").header("Authorization", authorization))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/performances/viewed").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.hasNext").value(false));
        assertThat(viewCount(USER)).isEqualTo(before);
        // 공연당 한 줄이다 — WITH_LISTING의 조회 행이 둘이어도 표시는 하나다.
        assertThat(hideCount(USER)).isEqualTo(2);
        assertThat(popular()).isEqualTo(popularBefore);

        mvc.perform(get("/api/performances/viewed")
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(OTHER_USER, Role.USER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    @DisplayName("PERF-VIEW-008: 지운 공연을 다시 보면 한 시간 창 안이어도 목록에 다시 나온다")
    void reviewBringsHiddenPerformanceBack() throws Exception {
        recordView(USER, WITH_LISTING, 10);
        mvc.perform(delete("/api/performances/viewed").header("Authorization", authorization))
                .andExpect(status().isNoContent());
        int before = viewCount(USER);

        // 10분 전에 봤으므로 이 조회는 PERF-VIEW-001의 중복이라 조회 행을 만들지 않는다.
        mvc.perform(post("/api/performances/{id}/views", WITH_LISTING).header("Authorization", authorization))
                .andExpect(status().isNoContent());

        assertThat(viewCount(USER)).isEqualTo(before);
        mvc.perform(get("/api/performances/viewed").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(WITH_LISTING));
    }

    @Test
    @DisplayName("PERF-VIEW-007·008: 순회 중에 지운 공연은 다음 페이지에서 빠지고 겹치거나 건너뛰는 공연이 없다")
    void hidingKeepsCursorConsistent() throws Exception {
        insertView(USER, SOLD_OUT, "2026-09-20 05:00:00.000000");
        insertView(USER, ENDED, "2026-09-20 04:00:00.000000");
        insertView(USER, WITH_LISTING, "2026-09-20 03:00:00.000000");

        String first = mvc.perform(get("/api/performances/viewed").param("limit", "1").header("Authorization", authorization))
                .andExpect(jsonPath("$.items[0].id").value(SOLD_OUT))
                .andReturn().getResponse().getContentAsString();
        // 이미 받은 줄과 아직 안 받은 줄을 하나씩 지운다.
        mvc.perform(delete("/api/performances/viewed/{id}", SOLD_OUT).header("Authorization", authorization))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/performances/viewed/{id}", ENDED).header("Authorization", authorization))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/performances/viewed").param("limit", "1")
                        .param("cursor", nextCursor(first)).header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(WITH_LISTING))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("PERF-VIEW-008: 최근 본 목록 지우기는 로그인 회원만 한다")
    void hidingRequiresAuthentication() throws Exception {
        mvc.perform(delete("/api/performances/viewed/{id}", WITH_LISTING)).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/performances/viewed")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/performances/viewed").param("all", "true").header("Authorization", authorization))
                .andExpect(status().isBadRequest());
    }

    /**
     * 먼저 온 찜을 커밋하지 않은 채 두고, 두 번째 요청이 유일 키 잠금을 기다릴 때 커밋한다.
     */
    @Test
    @DisplayName("PERF-WISH-001: 동시에 들어온 두 번째 찜도 성공이고 행은 하나다")
    void concurrentSecondWishSucceeds() throws Exception {
        var second = new TransactionTemplate(transactionManager).execute(tx -> {
            jdbc.sql("INSERT INTO performance_wish (user_id, performance_id, created_at) VALUES (:u, :p, UTC_TIMESTAMP(6))")
                    .param("u", USER).param("p", WITH_LISTING).update();
            var request = CompletableFuture.supplyAsync(() -> {
                try {
                    return mvc.perform(put("/api/performances/{id}/wish", WITH_LISTING).header("Authorization", authorization))
                            .andReturn().getResponse().getStatus();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.sql("""
                    SELECT COUNT(*) FROM performance_schema.data_lock_waits w
                    JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                    WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'performance_wish'
                    """).query(Integer.class).single() > 0);
            return request;
        });

        assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(204);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM performance_wish WHERE user_id = :u AND performance_id = :p")
                .param("u", USER).param("p", WITH_LISTING).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("PERF-WISH-004: 찜 목록은 커서로 이어지고 끝난 공연을 자르기 전에 빼서 페이지가 꽉 찬다")
    void wishListPagesWithCursor() throws Exception {
        // WITH_LISTING과 SOLD_OUT은 같은 시각에 찜했다(나중에 넣은 SOLD_OUT의 id가 크다).
        // ENDED는 가장 최근이지만 기간이 끝나 목록에 없다.
        insertWish(WITH_LISTING, "2026-09-20 03:00:00.123456");
        insertWish(SOLD_OUT, "2026-09-20 03:00:00.123456");
        insertWish(ENDED, "2026-09-21 03:00:00.000000");

        String first = mvc.perform(get("/api/performances/wishes").param("limit", "1").header("Authorization", authorization))
                .andExpect(status().isOk())
                // 행을 먼저 자르고 걸렀다면 ENDED 한 줄을 읽고 빈 페이지를 냈을 것이다.
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(SOLD_OUT))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();

        mvc.perform(get("/api/performances/wishes").param("limit", "1")
                        .param("cursor", nextCursor(first)).header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(WITH_LISTING))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));

        // 두 개를 한 번에 달라면 딱 두 개이고 다음이 없다. 끝난 공연이 "다음"으로 세지지 않는다.
        mvc.perform(get("/api/performances/wishes").param("limit", "2").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("PERF-WISH-001: 찜과 해제는 멱등하다 — 두 번 눌러도 행은 하나이고 없는 것을 지워도 성공이다")
    void wishIsIdempotent() throws Exception {
        Instant before = Instant.now().minusSeconds(1);
        mvc.perform(put("/api/performances/{id}/wish", WITH_LISTING).header("Authorization", authorization))
                .andExpect(status().isNoContent());
        Instant firstWishTime = wishTime();
        assertThat(firstWishTime).isBetween(before, Instant.now().plusSeconds(1));
        mvc.perform(put("/api/performances/{id}/wish", WITH_LISTING).header("Authorization", authorization))
                .andExpect(status().isNoContent());
        assertThat(wishCount()).isEqualTo(1);
        assertThat(wishTime()).isEqualTo(firstWishTime);

        for (int i = 0; i < 2; i++) {
            mvc.perform(delete("/api/performances/{id}/wish", WITH_LISTING).header("Authorization", authorization))
                    .andExpect(status().isNoContent());
        }
        assertThat(wishCount()).isZero();
    }

    private Instant wishTime() {
        return jdbc.sql("SELECT created_at FROM performance_wish WHERE user_id = :u AND performance_id = :p")
                .param("u", USER).param("p", WITH_LISTING)
                .query((rs, row) -> Utc.fromDb(rs, "created_at")).single();
    }

    @Test
    @DisplayName("PERF-WISH-002·003: 찜 목록은 매물 0건도 담고 끝난 공연만 빼며 행은 지우지 않는다")
    void wishListKeepsSoldOutAndDropsEnded() throws Exception {
        for (long id : new long[] { WITH_LISTING, SOLD_OUT, ENDED }) {
            mvc.perform(put("/api/performances/{id}/wish", id).header("Authorization", authorization))
                    .andExpect(status().isNoContent());
        }

        mvc.perform(get("/api/performances/wishes").header("Authorization", authorization))
                .andExpect(status().isOk())
                // 찜한 순서(최근 먼저)라 ENDED가 첫 줄이어야 하지만 기간이 끝나 빠진다.
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].id").value(SOLD_OUT))
                // 매물이 없어져도 찜은 남는다(PERF-WISH-003). 인기 목록과 규칙이 반대다.
                .andExpect(jsonPath("$.items[0].availableListingCount").value(0))
                .andExpect(jsonPath("$.items[1].id").value(WITH_LISTING))
                .andExpect(jsonPath("$.items[1].availableListingCount").value(3))
                .andExpect(jsonPath("$.items[1].lowestNormalPrice").value(40000));

        // 목록에서 뺀 것이 삭제는 아니다. 기간은 배치가 다시 읽어 고칠 수 있다.
        assertThat(wishCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("PERF-WISH-001: 찜한 공연 식별자를 한 번에 돌려준다 — 목록이 카드마다 묻지 않게")
    void returnsWishedIdsInOneCall() throws Exception {
        for (long id : new long[] { WITH_LISTING, ENDED }) {
            mvc.perform(put("/api/performances/{id}/wish", id).header("Authorization", authorization))
                    .andExpect(status().isNoContent());
        }

        mvc.perform(get("/api/performances/wished-ids").header("Authorization", authorization))
                .andExpect(status().isOk())
                // 목록 화면은 기간이 끝난 공연의 카드도 그릴 수 있다(검색·최근 본 공연). 그래서
                // 이 집합은 찜 목록과 달리 기간으로 걸러내지 않는다.
                .andExpect(jsonPath("$.performanceIds", hasSize(2)));

        mvc.perform(get("/api/performances/wished-ids")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("본인 것만 본다 — 토큰이 없으면 401이고 남의 찜은 내 목록에 없다")
    void listsAreOwnOnly() throws Exception {
        mvc.perform(get("/api/performances/viewed")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/performances/wishes")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/performances/{id}/wish", WITH_LISTING)).andExpect(status().isUnauthorized());

        jdbc.sql("INSERT INTO performance_wish(user_id,performance_id,created_at) VALUES(:u,:p,UTC_TIMESTAMP(6))")
                .param("u", OTHER_USER).param("p", WITH_LISTING).update();

        mvc.perform(get("/api/performances/wishes").header("Authorization", authorization))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    @DisplayName("없는 공연을 찜하면 404이고 limit은 1 이상 50 이하다")
    void rejectsUnknownPerformanceAndBadLimit() throws Exception {
        mvc.perform(put("/api/performances/{id}/wish", 999_999).header("Authorization", authorization))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PERFORMANCE_NOT_FOUND"));
        mvc.perform(delete("/api/performances/{id}/wish", 999_999).header("Authorization", authorization))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/performances/viewed").param("limit", "51").header("Authorization", authorization))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/performances/wishes").param("limit", "0").header("Authorization", authorization))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(get("/api/performances/wishes").param("cursor", "x").header("Authorization", authorization))
                .andExpect(status().isBadRequest());
    }

    private static String nextCursor(String body) {
        String cursor = JsonPath.read(body, "$.nextCursor");
        assertThat(cursor).isNotBlank();
        return cursor;
    }

    private void insertView(long userId, long performanceId, String viewedAt) {
        jdbc.sql("INSERT INTO performance_view(user_id,performance_id,viewed_at) VALUES(:u,:p,:at)")
                .param("u", userId).param("p", performanceId).param("at", viewedAt).update();
    }

    private void insertWish(long performanceId, String createdAt) {
        jdbc.sql("INSERT INTO performance_wish(user_id,performance_id,created_at) VALUES(:u,:p,:at)")
                .param("u", USER).param("p", performanceId).param("at", createdAt).update();
    }

    private int viewCount(long userId) {
        return jdbc.sql("SELECT COUNT(*) FROM performance_view WHERE user_id = :u")
                .param("u", userId).query(Integer.class).single();
    }

    private int hideCount(long userId) {
        return jdbc.sql("SELECT COUNT(*) FROM performance_view_hide WHERE user_id = :u")
                .param("u", userId).query(Integer.class).single();
    }

    private String popular() throws Exception {
        return mvc.perform(get("/api/performances/popular").param("limit", "20"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private int wishCount() {
        return jdbc.sql("SELECT COUNT(*) FROM performance_wish WHERE user_id = :u")
                .param("u", USER).query(Integer.class).single();
    }

    private void recordView(long userId, long performanceId, int minutesAgo) {
        jdbc.sql("""
                        INSERT INTO performance_view(user_id,performance_id,viewed_at)
                        VALUES(:u,:p,UTC_TIMESTAMP(6) - INTERVAL :ago MINUTE)
                        """).param("u", userId).param("p", performanceId).param("ago", minutesAgo).update();
    }

    private void insertPerformance(long id, char suffix, String title, String startsOn, String endsOn) {
        jdbc.sql("""
                        INSERT INTO performance(id,kopis_id,title,genre,venue_name,starts_on,ends_on,created_at,updated_at)
                        VALUES(:id,CONCAT('SHELF59',:suffix),:title,'대중음악','공연장',:startsOn,:endsOn,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                        """)
                .param("id", id).param("suffix", String.valueOf(suffix)).param("title", title)
                .param("startsOn", startsOn).param("endsOn", endsOn).update();
    }

    private void insertListing(long id, long sessionId, int price, String type) {
        jdbc.sql("""
                        INSERT INTO listing(id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                          seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                        VALUES(:id,:seller,:session,:type,2,'RESERVED','R',1,'A','12','[8,9]',TRUE,
                          '["PIN"]',:price,100000,FALSE,'AVAILABLE',0,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                        """)
                .param("id", id).param("seller", USER).param("session", sessionId)
                .param("price", price).param("type", type).update();
    }
}
