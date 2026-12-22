package com.getit.performance.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestAdmins;
import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
        "getit.scheduling.enabled=false",
        "getit.kopis.enabled=false",
        "getit.kopis.api-key=test-key",
        "getit.kopis.daily-call-budget=20",
        // 발견 창을 여기서 고정한다. 운영 기본값(3650일)에 기대면 아래 목이 정확한
        // 인자로 서 있어서 창 크기를 바꿀 때마다 이 테스트가 같이 깨진다.
        "getit.kopis.lookahead-days=6",
        "getit.kopis.min-request-interval=PT0S"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PerformanceSyncIntegrationTest {

    private static final LocalDate RUN_DATE = LocalDate.of(2026, 9, 2);

    @Autowired
    private PerformanceSyncService syncService;

    @Autowired
    private KopisProperties properties;

    @Autowired
    private PerformanceUpsertService upsertService;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenService tokenService;

    @MockitoBean
    private KopisClient kopisClient;

    @BeforeEach
    void cleanUp() {
        reset(kopisClient);
        properties.setDailyCallBudget(20);
        // 갱신 패스는 기본적으로 끈다. 켜는 테스트가 스스로 상한을 정한다.
        properties.setRefreshLimit(0);
        properties.setRefreshHorizonDays(30);
    }

    @Test
    void upsertIsIdempotentAndRefreshesAllOwnedFields() {
        // 멱등성은 업서트 자체의 성질이므로 발견 패스를 거치지 않고 직접 확인한다.
        // 발견 패스는 이미 있는 공연의 상세를 읽지 않으므로(PERF-BATCH-010) 두 번 돌려서는
        // 갱신이 일어나지 않는다. 기존 공연의 갱신은 별도 패스가 맡는다(PERF-BATCH-011).
        Instant syncedAt = Instant.parse("2026-09-02T19:00:00Z");
        assertThat(upsertService.upsert(detail("PF1", "첫 제목", "VIP석 150,000원"), 1200, syncedAt))
                .isEqualTo(PerformanceUpsertService.Outcome.CREATED);

        assertThat(upsertService.upsert(detail("PF1", "바뀐 제목", "R석 90,000원"), 900,
                syncedAt.plusSeconds(60)))
                .isEqualTo(PerformanceUpsertService.Outcome.UPDATED);

        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM performance WHERE kopis_id = 'PF1'")
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbcClient.sql("SELECT title FROM performance WHERE kopis_id = 'PF1'")
                .query(String.class).single()).isEqualTo("바뀐 제목");
        assertThat(jdbcClient.sql("SELECT seat_scale FROM performance WHERE kopis_id = 'PF1'")
                .query(Integer.class).single()).isEqualTo(900);
        assertThat(jdbcClient.sql("SELECT seat_grade_parsed FROM performance WHERE kopis_id = 'PF1'")
                .query(Boolean.class).single()).isTrue();
        // PERF-BATCH-009: 출연진(prfcast)도 적재 필드다.
        assertThat(jdbcClient.sql("SELECT cast_names FROM performance WHERE kopis_id = 'PF1'")
                .query(String.class).single()).isEqualTo("배우 하나, 배우 둘 등");
        // PERF-BATCH-009: 관람연령(prfage)은 개월로 풀어 적재한다.
        assertThat(jdbcClient.sql("SELECT min_age_months FROM performance WHERE kopis_id = 'PF1'")
                .query(Integer.class).single()).isEqualTo(84);
    }

    @Test
    void discoveryReadsDetailsOnlyForUnknownPerformances() {
        when(kopisClient.getPerformances(RUN_DATE, RUN_DATE.plusDays(6), 1, 100))
                .thenReturn(new KopisClient.Page(List.of("PF1"), false));
        when(kopisClient.getPerformance("PF1")).thenReturn(detail("PF1", "첫 제목", "VIP석 150,000원"));
        when(kopisClient.getSeatScale("FC1")).thenReturn(1200);
        assertThat(syncService.synchronize(RUN_DATE).createdCount()).isEqualTo(1);

        reset(kopisClient);
        when(kopisClient.getPerformances(RUN_DATE, RUN_DATE.plusDays(6), 1, 100))
                .thenReturn(new KopisClient.Page(List.of("PF1", "PF2"), false));
        when(kopisClient.getPerformance("PF2")).thenReturn(detail("PF2", "새 공연", "R석 90,000원"));
        when(kopisClient.getSeatScale("FC1")).thenReturn(800);

        SyncRunSummary second = syncService.synchronize(RUN_DATE);

        assertThat(second.attemptedCount()).isEqualTo(1);
        assertThat(second.createdCount()).isEqualTo(1);
        assertThat(second.updatedCount()).isZero();
        verify(kopisClient, never()).getPerformance("PF1");
        verify(kopisClient).getPerformance("PF2");
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM performance").query(Integer.class).single())
                .isEqualTo(2);
        // 기존 공연은 손대지 않았다.
        assertThat(jdbcClient.sql("SELECT title FROM performance WHERE kopis_id = 'PF1'")
                .query(String.class).single()).isEqualTo("첫 제목");
    }

    @Test
    void onePersistenceFailureRollsBackOnlyThatPerformanceAndContinues() {
        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(List.of("PF2"), false));
        when(kopisClient.getPerformance("PF2")).thenReturn(detail("PF2", "기존 제목", "R석 80,000원"));
        when(kopisClient.getSeatScale(any())).thenReturn(500);
        syncService.synchronize(RUN_DATE);

        reset(kopisClient);
        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(List.of("PF1", "PF2", "PF4", "PF3"), false));
        when(kopisClient.getPerformance("PF1")).thenReturn(detail("PF1", "첫 공연", "R석 80,000원"));
        // 저장에 실패하는 쪽을 신규 식별자로 둔다. 이미 적재된 PF2는 발견 패스가 상세를
        // 읽지 않으므로(PERF-BATCH-010) 여기서 실패를 만들 수 없다.
        when(kopisClient.getPerformance("PF4")).thenReturn(detail("PF4", "가".repeat(256), "R석 90,000원"));
        when(kopisClient.getPerformance("PF3")).thenReturn(detail("PF3", "세 번째 공연", "전석무료"));
        when(kopisClient.getSeatScale(any())).thenReturn(500);

        SyncRunSummary result = syncService.synchronize(RUN_DATE);

        assertThat(result.attemptedCount()).isEqualTo(3);
        assertThat(result.createdCount()).isEqualTo(2);
        assertThat(result.skippedCount()).isEqualTo(1);
        assertThat(result.failures()).containsExactly(new SyncFailure("PF4", SyncFailureReason.PERSIST_FAILED));
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM performance WHERE kopis_id = 'PF4'")
                .query(Integer.class).single()).isZero();
        verify(kopisClient, never()).getPerformance("PF2");
        assertThat(jdbcClient.sql("SELECT title FROM performance WHERE kopis_id = 'PF2'")
                .query(String.class).single()).isEqualTo("기존 제목");
        assertThat(jdbcClient.sql("SELECT seat_grade_parsed FROM performance WHERE kopis_id = 'PF3'")
                .query(Boolean.class).single()).isFalse();
        assertThat(jdbcClient.sql("SELECT seat_grade_prices FROM performance WHERE kopis_id = 'PF3'")
                .query(String.class).single()).isEqualTo("{}");
    }

    @Test
    void stopsNormallyBeforeStartingAnItemWithoutEnoughBudget() {
        properties.setDailyCallBudget(3);
        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(List.of("PF1", "PF2"), false));
        when(kopisClient.getPerformance("PF1")).thenReturn(detail("PF1", "첫 공연", "R석 80,000원"));
        when(kopisClient.getSeatScale("FC1")).thenReturn(500);

        SyncRunSummary result = syncService.synchronize(RUN_DATE);

        assertThat(result.budgetExhausted()).isTrue();
        assertThat(result.attemptedCount()).isEqualTo(1);
        assertThat(result.skippedCount()).isZero();
        verify(kopisClient, never()).getPerformance("PF2");

        reset(kopisClient);
        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(List.of("PF1", "PF2"), false));
        when(kopisClient.getPerformance("PF2")).thenReturn(detail("PF2", "둘째 공연", "R석 90,000원"));
        when(kopisClient.getSeatScale("FC1")).thenReturn(500);

        SyncRunSummary resumed = syncService.synchronize(RUN_DATE.plusWeeks(1));

        assertThat(resumed.budgetExhausted()).isFalse();
        assertThat(resumed.attemptedCount()).isEqualTo(1);
        assertThat(resumed.createdCount()).isEqualTo(1);
        verify(kopisClient, never()).getPerformance("PF1");
        verify(kopisClient).getPerformance("PF2");
    }

    @Test
    void refreshPassReReadsOldestFirstUpToTheLimit() {
        Instant old = Instant.parse("2026-08-20T00:00:00Z");
        upsertService.upsert(detail("PF_OLD", "오래된 제목", "R석 80,000원"), 500, old);
        upsertService.upsert(detail("PF_NEW", "최근 제목", "R석 80,000원"), 500, old.plusSeconds(3600));

        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(List.of(), false));
        when(kopisClient.getPerformance("PF_OLD"))
                .thenReturn(detail("PF_OLD", "갱신된 제목", "VIP석 150,000원"));
        when(kopisClient.getSeatScale("FC1")).thenReturn(1100);
        properties.setRefreshLimit(1);

        SyncRunSummary result = syncService.synchronize(RUN_DATE);

        assertThat(result.updatedCount()).isEqualTo(1);
        assertThat(result.createdCount()).isZero();
        verify(kopisClient).getPerformance("PF_OLD");
        verify(kopisClient, never()).getPerformance("PF_NEW");
        assertThat(jdbcClient.sql("SELECT title FROM performance WHERE kopis_id = 'PF_OLD'")
                .query(String.class).single()).isEqualTo("갱신된 제목");
        assertThat(jdbcClient.sql("SELECT seat_scale FROM performance WHERE kopis_id = 'PF_OLD'")
                .query(Integer.class).single()).isEqualTo(1100);
        assertThat(jdbcClient.sql("SELECT title FROM performance WHERE kopis_id = 'PF_NEW'")
                .query(String.class).single()).isEqualTo("최근 제목");
    }

    /**
     * S15P21B105-136의 완료 조건 — "발견 패스가 예산을 다 쓴 실행에서는 갱신 호출이 0회다".
     *
     * <p>예산은 발견에 먼저 준다. 행이 없으면 판매자가 매물을 등록할 수 없고
     * ({@code PERF-SESSION-005}), 값이 조금 낡은 것은 다음 실행이 따라잡는다. 이 순서가
     * 뒤집히면 신규 적재가 갱신에 밀려 카탈로그가 영영 따라오지 못한다.
     */
    @Test
    void refreshPassIsSkippedWhenDiscoveryExhaustsTheBudget() {
        // 갱신 대상을 미리 둔다. 예산이 있었다면 읽혔을 공연이다.
        upsertService.upsert(detail("PF_OLD", "오래된 제목", "R석 80,000원"), 500,
                Instant.parse("2026-08-20T00:00:00Z"));
        properties.setRefreshLimit(200);
        // 목록 1 + 신규 상세 1 + 공연시설 1 = 3. 갱신에 남는 예산이 없다.
        properties.setDailyCallBudget(3);
        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(List.of("PF_NEW"), false));
        when(kopisClient.getPerformance("PF_NEW")).thenReturn(detail("PF_NEW", "신규 공연", "R석 90,000원"));
        when(kopisClient.getSeatScale("FC1")).thenReturn(500);

        SyncRunSummary result = syncService.synchronize(RUN_DATE);

        assertThat(result.createdCount()).isEqualTo(1);
        assertThat(result.updatedCount()).isZero();
        verify(kopisClient).getPerformance("PF_NEW");
        verify(kopisClient, never()).getPerformance("PF_OLD");
        assertThat(jdbcClient.sql("SELECT title FROM performance WHERE kopis_id = 'PF_OLD'")
                .query(String.class).single()).isEqualTo("오래된 제목");
    }

    @Test
    void refreshPassSkipsEndedPerformancesAndThoseBeyondTheHorizon() {
        Instant syncedAt = Instant.parse("2026-08-20T00:00:00Z");
        upsertService.upsert(
                detail("PF_ENDED", "끝난 공연", "R석 80,000원",
                        RUN_DATE.minusDays(10), RUN_DATE.minusDays(1)),
                500, syncedAt);
        upsertService.upsert(
                detail("PF_FAR", "먼 공연", "R석 80,000원",
                        RUN_DATE.plusDays(31), RUN_DATE.plusDays(40)),
                500, syncedAt);

        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(List.of(), false));
        properties.setRefreshLimit(200);

        SyncRunSummary result = syncService.synchronize(RUN_DATE);

        assertThat(result.attemptedCount()).isZero();
        assertThat(result.updatedCount()).isZero();
        verify(kopisClient, never()).getPerformance(any());
        verify(kopisClient, never()).getSeatScale(any());
    }

    @Test
    @DisplayName("PERF-BATCH-006: 실행이 통째로 끊기면 중단 사유가 기록되고 서비스 키는 가려진다")
    void abortedRunRecordsItsReasonWithCredentialsMasked() throws Exception {
        // 목록 조회가 예외로 끊긴다. 예전에는 이 실행이 "시도 0 · 생성 0 · 실패 0"으로 남아
        // 관리자 화면에서 정상 실행과 구분되지 않았다(S15P21B105-134에서 진단이 늦었다).
        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenThrow(new IllegalStateException(
                        "요청 실패 http://kopis.or.kr/openApi/restful/pblprfr?service=SECRETKEY123&page=1"));

        SyncRunSummary summary = syncService.synchronize(RUN_DATE);

        // 요약은 그대로 0이다 — 그래서 기록 쪽에 사유가 남아야 한다.
        assertThat(summary.attemptedCount()).isZero();

        TestAdmins.grant(jdbcClient, 1L);
        mockMvc.perform(get("/api/admin/performance-sync-runs")
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(1L, Role.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].abortedReason").value(
                        "IllegalStateException: 요청 실패 http://kopis.or.kr/openApi/restful/pblprfr?service=***&page=1"))
                // 항목별 실패와는 다른 축이다. 실행이 끊겼으므로 항목 실패는 0건이다.
                .andExpect(jsonPath("$.items[0].failures").isEmpty())
                .andExpect(jsonPath("$.items[0].finishedAt").isNotEmpty());
    }

    @Test
    @DisplayName("정상 종료한 실행의 중단 사유는 비어 있다 — 항목 실패와 다른 축이다")
    void normalRunHasNoAbortedReason() throws Exception {
        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(List.of("PF1"), false));
        when(kopisClient.getPerformance("PF1")).thenThrow(new KopisException(
                SyncFailureReason.KOPIS_CALL_FAILED, "원문은 저장하지 않는다"));

        syncService.synchronize(RUN_DATE);

        TestAdmins.grant(jdbcClient, 1L);
        mockMvc.perform(get("/api/admin/performance-sync-runs")
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(1L, Role.ADMIN)))
                .andExpect(status().isOk())
                // 항목 한 건이 실패했어도 실행은 계속됐다(PERF-BATCH-005).
                .andExpect(jsonPath("$.items[0].failures[0].reason").value("KOPIS_CALL_FAILED"))
                .andExpect(jsonPath("$.items[0].abortedReason").doesNotExist());
    }

    @Test
    void continuesToTheNextPageWhenOneListPageFails() {
        // KOPIS는 간헐적으로 400을 돌려준다. 한 페이지 실패로 실행을 끝내면 그 뒤 페이지가
        // 통째로 빠진다. 빠진 공연은 다음 실행이 가져온다.
        when(kopisClient.getPerformances(any(), any(), eq(1), eq(100)))
                .thenReturn(new KopisClient.Page(List.of("PF1"), true));
        when(kopisClient.getPerformances(any(), any(), eq(2), eq(100)))
                .thenThrow(new KopisException(SyncFailureReason.KOPIS_CALL_FAILED, "일시적 400"));
        when(kopisClient.getPerformances(any(), any(), eq(3), eq(100)))
                .thenReturn(new KopisClient.Page(List.of("PF3"), false));
        when(kopisClient.getPerformance("PF1")).thenReturn(detail("PF1", "첫 공연", "R석 80,000원"));
        when(kopisClient.getPerformance("PF3")).thenReturn(detail("PF3", "셋째 공연", "R석 90,000원"));
        when(kopisClient.getSeatScale(any())).thenReturn(500);

        SyncRunSummary result = syncService.synchronize(RUN_DATE);

        assertThat(result.createdCount()).isEqualTo(2);
        assertThat(result.skippedCount()).isZero();
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM performance").query(Integer.class).single())
                .isEqualTo(2);
    }

    @Test
    void stopsAfterConsecutiveKopisCallFailures() {
        // KOPIS는 호출이 몰리면 이후 요청을 전부 400으로 끊는다. 한 번 막히면 남은 항목도
        // 전부 실패하므로 계속 두드리지 않고 중단한다.
        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(
                        List.of("PF1", "PF2", "PF3", "PF4", "PF5", "PF6",
                                "PF7", "PF8", "PF9", "PF10", "PF11", "PF12"),
                        false));
        when(kopisClient.getPerformance(any())).thenThrow(
                new KopisException(SyncFailureReason.KOPIS_CALL_FAILED, "호출이 막혔다"));

        SyncRunSummary result = syncService.synchronize(RUN_DATE);

        assertThat(result.attemptedCount()).isEqualTo(10);
        assertThat(result.skippedCount()).isEqualTo(10);
        assertThat(result.createdCount()).isZero();
        assertThat(jdbcClient
                .sql("SELECT aborted_reason FROM performance_sync_run ORDER BY id DESC LIMIT 1")
                .query(String.class).single())
                .contains("연속 10회");
        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM performance").query(Integer.class).single())
                .isZero();
    }

    @Test
    void adminCanReadRunsButUserCannot() throws Exception {
        when(kopisClient.getPerformances(any(), any(), anyInt(), eq(100)))
                .thenReturn(new KopisClient.Page(List.of("PF1"), false));
        when(kopisClient.getPerformance("PF1")).thenThrow(new KopisException(
                SyncFailureReason.KOPIS_CALL_FAILED, "원문은 저장하지 않는다"));
        syncService.synchronize(RUN_DATE);

        mockMvc.perform(get("/api/admin/performance-sync-runs"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/admin/performance-sync-runs")
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(1L, Role.USER)))
                .andExpect(status().isForbidden());
        TestAdmins.grant(jdbcClient, 1L);
        mockMvc.perform(get("/api/admin/performance-sync-runs")
                        .header("Authorization", "Bearer " + tokenService.issueAccessToken(1L, Role.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].attemptedCount").value(1))
                .andExpect(jsonPath("$.items[0].skippedCount").value(1))
                .andExpect(jsonPath("$.items[0].failures[0].kopisId").value("PF1"))
                .andExpect(jsonPath("$.items[0].failures[0].reason").value("KOPIS_CALL_FAILED"))
                .andExpect(jsonPath("$.items[0].finishedAt").isNotEmpty());
    }

    private KopisClient.Detail detail(String id, String title, String priceGuidance) {
        return detail(id, title, priceGuidance, LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 8));
    }

    private KopisClient.Detail detail(
            String id, String title, String priceGuidance, LocalDate startsOn, LocalDate endsOn) {
        return new KopisClient.Detail(
                id,
                title,
                startsOn,
                endsOn,
                "뮤지컬",
                "https://example.com/poster.gif",
                "공연장",
                "FC1",
                priceGuidance,
                "배우 하나, 배우 둘 등",
                84);
    }
}
