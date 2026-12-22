package com.getit.search;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/**
 * SRCH-BOT-022~024·SRCH-FLT-011·PERF-SYNOP-003·004. 임베딩 작업은 다른 스레드에서 자기 연결로 DB를 읽는다.
 * 그래서 이 클래스는 트랜잭션으로 감싸지 않고 데이터를 커밋한 뒤 지운다.
 */
@SpringBootTest(properties = "getit.search.synopsis-embedding.batch-size=1000")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SearchThemeApiTest {

    private static final long USER = 58001L;
    private static final String MODEL = "test-embedding";
    private static final String GISELLE = "순박한 시골 처녀 지젤은 신분을 속인 귀족 청년과 사랑에 빠지지만 배신을 알고 죽음에 이른다.";
    private static final String FLOWER = "남편들이 축구를 보러 간 사이 아내들이 남편으로 변장하는 소동을 벌이는 코미디.";
    private static final String WUTHERING = "버려진 아이 히스클리프와 캐서린의 이루어질 수 없는 사랑과 복수.";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired JwtTokenService tokens;
    @Autowired ThemeResolver themes;
    @Autowired SynopsisEmbeddingJob job;
    @MockitoBean OpenAiSearchClient client;
    @MockitoBean OpenAiEmbeddingClient embeddings;
    @MockitoBean SearchChatRateLimit rateLimit;

    String authorization;

    @BeforeEach
    void fixtures() {
        authorization = "Bearer " + tokens.issueAccessToken(USER, Role.USER);
        when(embeddings.model()).thenReturn(MODEL);
        jdbc.sql("INSERT INTO `user`(id,email,password_hash,nickname,created_at,updated_at) VALUES(:id,'theme@example.test','x','구매자',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))")
                .param("id", USER).update();
        performance(58001, "지젤", "무용(서양/한국무용)", GISELLE, new float[] {1, 0, 0});
        performance(58002, "꽃의 비밀", "연극", FLOWER, new float[] {0, 1, 0});
        // 줄거리는 주제에 잘 맞지만 AVAILABLE 매물이 없다 — 후보가 되면 안 된다.
        performance(58003, "폭풍의 언덕", "연극", WUTHERING, new float[] {0.9f, 0.1f, 0});
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (58001,58001,'2026-10-12 10:00:00',UTC_TIMESTAMP(6)),(58002,58002,'2026-10-13 10:00:00',UTC_TIMESTAMP(6)),(58003,58003,'2026-10-14 10:00:00',UTC_TIMESTAMP(6))")
                .update();
        listing(58001, 58001, "AVAILABLE");
        listing(58002, 58002, "AVAILABLE");
        listing(58003, 58003, "SOLD");
        themes.invalidate();
    }

    @AfterEach
    void cleanup() {
        jdbc.sql("DELETE FROM listing WHERE id BETWEEN 58001 AND 58099").update();
        jdbc.sql("DELETE FROM performance_session WHERE id BETWEEN 58001 AND 58099").update();
        jdbc.sql("DELETE FROM performance WHERE id BETWEEN 58001 AND 58099").update();
        jdbc.sql("DELETE FROM `user` WHERE id = :id").param("id", USER).update();
        themes.invalidate();
    }

    private void performance(long id, String title, String genre, String synopsis, float[] vector) {
        jdbc.sql("""
                INSERT INTO performance(id,kopis_id,title,genre,venue_name,starts_on,ends_on,synopsis,synopsis_embedding,
                  synopsis_embedding_model,created_at,updated_at)
                VALUES (:id,:kopis,:title,:genre,'공연장','2026-10-01','2026-10-31',:synopsis,:vector,:model,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).param("id", id).param("kopis", "THEME" + id).param("title", title).param("genre", genre)
                .param("synopsis", synopsis).param("vector", vector == null ? null : OpenAiEmbeddingClient.toBytes(vector))
                .param("model", vector == null ? null : MODEL).update();
    }

    private void listing(long id, long session, String status) {
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                  seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                VALUES (:id,:seller,:session,'NORMAL',2,'RESERVED','R',1,'A','12','[8,9]',TRUE,
                  '["PIN"]',50000,100000,FALSE,:status,0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                """).param("id", id).param("seller", USER).param("session", session).param("status", status).update();
    }

    private void slots(String theme, List<String> genres) {
        slots(theme, genres, null);
    }

    private void slots(String theme, List<String> genres, Integer maxUnitPrice) {
        when(client.interpret(anyString(), any(), any())).thenReturn(new OpenAiSearchClient.Result(
                new SearchChatSlots(null, null, null, null, List.of(), List.of(), List.of(), List.of(), null, null, false,
                        List.of(), genres, null, theme, maxUnitPrice, null, "PRICE_ASC", List.of()), null));
    }

    private org.springframework.test.web.servlet.ResultActions chat(String query) throws Exception {
        return mvc.perform(post("/api/search/chat").header("Authorization", authorization)
                .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"" + query + "\"}"));
    }

    @SuppressWarnings("unchecked")
    private List<String> rankedCandidates() {
        ArgumentCaptor<List<String>> candidates = ArgumentCaptor.forClass(List.class);
        verify(client).rank(anyString(), candidates.capture(), any());
        return candidates.getValue();
    }

    /**
     * AC-SRCH-BOT-022·023: 확실한 조건을 통과한 매물이 있는 공연만 판정하고, 고른 공연이 칩과 공연 집합 필터로
     * 돌아온다. 범위가 작으면 임베딩을 부르지 않고 전부 판정한다.
     */
    @Test
    void judgesEveryPerformanceThatPassedTheConditionsAndCarriesThePicks() throws Exception {
        slots("애절한 사랑 이야기", List.of());
        when(client.rank(anyString(), anyList(), any())).thenReturn(List.of(0));

        chat("애절한 사랑 이야기").andExpect(status().isOk())
                .andExpect(jsonPath("$.interpretation.filters.performanceIds[0]").value(58001))
                .andExpect(jsonPath("$.interpretation.chips[?(@.filter == 'performanceIds')].label").value(hasItem("주제 · 애절한 사랑 이야기")))
                .andExpect(jsonPath("$.interpretation.chips[?(@.filter == 'performanceIds')].source").value(hasItem("themeQuery")))
                .andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.search.items[*].performanceId", everyItem(is(58001))));

        // 폭풍의 언덕은 줄거리가 맞아도 매물이 없어 판정 대상이 아니다. 모델은 주제어와 순번 목록만 받는다.
        List<String> candidates = rankedCandidates();
        assertThat(candidates).hasSize(2);
        assertThat(candidates.getFirst()).startsWith("지젤 (무용(서양/한국무용)): ");
        assertThat(candidates).noneMatch(c -> c.startsWith("폭풍의 언덕"));
        verify(client).rank(org.mockito.ArgumentMatchers.eq("애절한 사랑 이야기"), anyList(), any());
        verify(embeddings, never()).embed(anyString(), any());

        // 다음 페이지는 수동 검색과 같은 요청이다. 모델을 다시 부르지 않는다.
        mvc.perform(get("/api/search/listings").param("performanceIds", "58001")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].performanceId", everyItem(is(58001))));
        verify(client, times(1)).rank(anyString(), anyList(), any());
    }

    /** AC-SRCH-BOT-022: 장르 같은 확실한 조건이 먼저 걸려, 판정 대상에 다른 장르가 들어가지 않는다. */
    @Test
    void certainConditionsNarrowWhatTheModelJudges() throws Exception {
        slots("사랑", List.of("연극"));
        when(client.rank(anyString(), anyList(), any())).thenReturn(List.of(0));

        chat("사랑 이야기 연극").andExpect(status().isOk())
                .andExpect(jsonPath("$.interpretation.filters.performanceIds[0]").value(58002))
                .andExpect(jsonPath("$.interpretation.filters.performanceIds.length()").value(1));
        assertThat(rankedCandidates()).containsExactly("꽃의 비밀 (연극): " + FLOWER);
    }

    /** AC-SRCH-BOT-022: 조건만으로 0건이면 판정할 공연이 없어 모델을 부르지 않는다. 0건의 이유는 조건이다. */
    @Test
    void noPerformancePassingTheConditionsSkipsTheModel() throws Exception {
        slots("사랑", List.of(), 1);

        chat("1원 이하 사랑 이야기").andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(0))
                .andExpect(jsonPath("$.unresolvedValues[*].filter", org.hamcrest.Matchers.not(hasItem("themeQuery"))));
        verify(client, never()).rank(anyString(), anyList(), any());
        verify(embeddings, never()).embed(anyString(), any());
    }

    /** SRCH-BOT-022: 고른 작품의 다른 지역 공연도 매물이 있으면 함께 담는다. */
    @Test
    void pickedWorkBringsItsOtherRegionalRuns() throws Exception {
        performance(58004, "지젤 [대구]", "무용(서양/한국무용)", GISELLE, new float[] {1, 0, 0});
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (58004,58004,'2026-10-16 10:00:00',UTC_TIMESTAMP(6))").update();
        listing(58004, 58004, "AVAILABLE");
        slots("애절한 사랑", List.of());
        when(client.rank(anyString(), anyList(), any())).thenReturn(List.of(0));

        chat("애절한 사랑").andExpect(status().isOk())
                .andExpect(jsonPath("$.interpretation.filters.performanceIds", org.hamcrest.Matchers.containsInAnyOrder(58001, 58004)));
    }

    /**
     * SRCH-BOT-022: 범위가 판정 상한을 넘으면 주제어만 임베딩해 후보를 줄인다 — 요청 문장 전체가 아니다.
     * 같은 작품은 후보에 한 번만 오른다.
     */
    @Test
    void wideScopeEmbedsOnlyTheThemeToNarrowCandidates() throws Exception {
        performance(58004, "지젤 [대구]", "무용(서양/한국무용)", GISELLE, new float[] {1, 0, 0});
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (58004,58004,'2026-10-16 10:00:00',UTC_TIMESTAMP(6))").update();
        listing(58004, 58004, "AVAILABLE");
        themes.invalidate();
        ReflectionTestUtils.setField(themes, "judgeAll", 1);
        try {
            slots("애절한 사랑", List.of());
            when(embeddings.embed(anyString(), any())).thenReturn(new float[] {1, 0, 0});
            when(client.rank(anyString(), anyList(), any())).thenReturn(List.of(0));

            chat("이번 주말 애절한 사랑 뮤지컬").andExpect(status().isOk())
                    .andExpect(jsonPath("$.interpretation.filters.performanceIds", org.hamcrest.Matchers.containsInAnyOrder(58001, 58004)));
            verify(embeddings).embed(org.mockito.ArgumentMatchers.eq("애절한 사랑"), any());
            List<String> candidates = rankedCandidates();
            assertThat(candidates.getFirst()).startsWith("지젤");
            assertThat(candidates).filteredOn(c -> c.startsWith("지젤")).hasSize(1);

            // 같은 주제어가 다시 오면 임베딩을 다시 부르지 않는다.
            chat("이번 주말 애절한 사랑 뮤지컬").andExpect(status().isOk());
            verify(embeddings).embed(org.mockito.ArgumentMatchers.eq("애절한 사랑"), any());
        } finally {
            ReflectionTestUtils.setField(themes, "judgeAll", 40);
        }
    }

    /** SRCH-BOT-022: 같은 작품은 지역·회차 표기를 떼고 묶는다. 겹친 괄호도 뗀다. */
    @Test
    void workNameDropsRegionAndRunMarks() {
        assertThat(ThemeResolver.work("광화문 연가 [대구]")).isEqualTo("광화문 연가");
        assertThat(ThemeResolver.work("지브리 & 디즈니 오케스트라 콘서트 [고양 (앵콜) ]")).isEqualTo("지브리 & 디즈니 오케스트라 콘서트");
        assertThat(ThemeResolver.work("국립발레단, 지젤")).isEqualTo("국립발레단, 지젤");
    }

    /** SRCH-BOT-022: 범위가 넓으면 줄거리(STORY)와 소개 문구(INTRO)를 묶음마다 따로 뽑는다 — 둘 다 후보에 오른다. */
    @Test
    void wideScopeDrawsStoryAndIntroFromSeparatePools() throws Exception {
        performance(58005, "홍보 연극", "연극", "사랑과 감동이 가득한 대학로 최고의 연극!", new float[] {1, 0, 0});
        jdbc.sql("UPDATE performance SET synopsis_kind = 'INTRO' WHERE id = 58005").update();
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (58005,58005,'2026-10-17 10:00:00',UTC_TIMESTAMP(6))").update();
        listing(58005, 58005, "AVAILABLE");
        themes.invalidate();
        ReflectionTestUtils.setField(themes, "judgeAll", 1);
        try {
            slots("애절한 사랑", List.of());
            when(embeddings.embed(anyString(), any())).thenReturn(new float[] {1, 0, 0});
            when(client.rank(anyString(), anyList(), any())).thenReturn(List.of(0));

            chat("애절한 사랑").andExpect(status().isOk());
            List<String> candidates = rankedCandidates();
            assertThat(candidates).anyMatch(c -> c.startsWith("지젤"));
            assertThat(candidates).anyMatch(c -> c.startsWith("홍보 연극"));
        } finally {
            ReflectionTestUtils.setField(themes, "judgeAll", 40);
        }
    }

    /** SRCH-BOT-022: 주제어에 음악 스타일이 있으면 그 style_tag가 붙은 공연을 임베딩 순위와 관계없이 후보에 넣는다. */
    @Test
    void musicStyleThemeAddsTaggedConcertsAsCandidates() throws Exception {
        performance(58006, "가수 라이브 콘서트", "대중음악", null, new float[] {0, 0, 1});
        jdbc.sql("UPDATE performance SET style_tag = '트로트' WHERE id = 58006").update();
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (58006,58006,'2026-10-18 10:00:00',UTC_TIMESTAMP(6))").update();
        listing(58006, 58006, "AVAILABLE");
        themes.invalidate();
        ReflectionTestUtils.setField(themes, "judgeAll", 1);
        try {
            slots("트로트", List.of());
            when(embeddings.embed(anyString(), any())).thenReturn(new float[] {1, 0, 0});
            when(client.rank(anyString(), anyList(), any())).thenReturn(List.of());

            chat("트로트 공연").andExpect(status().isOk());
            assertThat(rankedCandidates()).anyMatch(c -> c.startsWith("가수 라이브 콘서트"));
        } finally {
            ReflectionTestUtils.setField(themes, "judgeAll", 40);
        }
    }

    /** AC-SRCH-BOT-024 ①: 재정렬이 답하지 않으면 주제를 빼고 판정을 못 했다고 알린다. 임베딩 순서로 대신하지 않는다. */
    @Test
    void failedJudgingDropsTheThemeAndSaysSo() throws Exception {
        slots("애절한 사랑", List.of());
        when(client.rank(anyString(), anyList(), any())).thenReturn(null);

        chat("애절한 사랑").andExpect(status().isOk())
                .andExpect(jsonPath("$.unresolvedValues[0].filter").value("themeQuery"))
                .andExpect(jsonPath("$.unresolvedValues[0].reason").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.interpretation.filters.performanceIds").isEmpty())
                .andExpect(jsonPath("$.totalCount").value(greaterThan(0)))
                .andExpect(jsonPath("$.fallback").doesNotExist());
    }

    /** AC-SRCH-BOT-024 ②: 범위가 넓어 임베딩이 필요한데 실패하면 주제를 빼고 나머지로 결과를 주며 알린다. */
    @Test
    void failedEmbeddingDropsTheThemeAndSaysSo() throws Exception {
        ReflectionTestUtils.setField(themes, "judgeAll", 1);
        try {
            slots("애절한 사랑", List.of());
            when(embeddings.embed(anyString(), any())).thenReturn(null);

            chat("애절한 사랑").andExpect(status().isOk())
                    .andExpect(jsonPath("$.unresolvedValues[0].reason").value("UNAVAILABLE"))
                    .andExpect(jsonPath("$.totalCount").value(greaterThan(0)));
            verify(client, never()).rank(anyString(), anyList(), any());
        } finally {
            ReflectionTestUtils.setField(themes, "judgeAll", 40);
        }
    }

    /** 색인이 비어 있으면 "맞는 공연이 없다"가 아니라 판정하지 못한 것이다(SRCH-BOT-024). 임베딩 모델을 바꾼 직후가 그렇다. */
    @Test
    void emptyIndexIsUnavailableNotMissing() throws Exception {
        jdbc.sql("UPDATE performance SET synopsis_embedding_model = 'old-model' WHERE id BETWEEN 58001 AND 58099").update();
        themes.invalidate();
        ReflectionTestUtils.setField(themes, "judgeAll", 1);
        try {
            slots("애절한 사랑", List.of());
            when(embeddings.embed(anyString(), any())).thenReturn(new float[] {1, 0, 0});

            chat("애절한 사랑").andExpect(status().isOk())
                    .andExpect(jsonPath("$.unresolvedValues[0].reason").value("UNAVAILABLE"))
                    .andExpect(jsonPath("$.totalCount").value(greaterThan(0)));
        } finally {
            ReflectionTestUtils.setField(themes, "judgeAll", 40);
        }
    }

    /** AC-SRCH-BOT-024 ③: 맞는 공연이 없으면 없는 주제다 — 결과를 비우고 장르 대안을 준다. */
    @Test
    void themeWithNoMatchIsAMissingSubject() throws Exception {
        slots("우주 전쟁", List.of());
        when(client.rank(anyString(), anyList(), any())).thenReturn(List.of());

        chat("우주 전쟁 이야기").andExpect(status().isOk())
                .andExpect(jsonPath("$.unresolvedValues[0].filter").value("themeQuery"))
                .andExpect(jsonPath("$.unresolvedValues[0].reason").value("NOT_FOUND"))
                .andExpect(jsonPath("$.totalCount").value(0))
                .andExpect(jsonPath("$.search.items").isEmpty())
                .andExpect(jsonPath("$.refinements[*].filter", everyItem(is("genres"))));
    }

    /** AC-SRCH-FLT-011: 공연 집합은 최대 서른 개이고 비정수는 형식 오류다. */
    @Test
    void validatesThePerformanceSetFilter() throws Exception {
        String thirty = java.util.stream.IntStream.rangeClosed(1, 30).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining(","));
        mvc.perform(get("/api/search/listings").param("performanceIds", thirty)).andExpect(status().isOk());
        mvc.perform(get("/api/search/listings").param("performanceIds", thirty + ",31"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(get("/api/search/listings").param("performanceIds", "58001,abc")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/search/filter-options").param("performanceIds", "58001,58002")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(2))
                .andExpect(jsonPath("$.options.performanceIds").doesNotExist());
    }

    /** AC-PERF-SYNOP-003·004: 임베딩이 없거나 다른 모델의 것인 줄거리를 채우고, 실패한 행은 남긴다. */
    @Test
    void embeddingJobFillsMissingVectorsAndLeavesFailuresForTheNextRun() {
        performance(58010, "새 줄거리", "뮤지컬", "새로 들어온 줄거리", null);
        performance(58011, "옛 모델", "뮤지컬", "옛 모델로 만든 줄거리", new float[] {0, 0, 1});
        jdbc.sql("UPDATE performance SET synopsis_embedding_model = 'old-model' WHERE id = 58011").update();
        performance(58012, "실패할 줄거리", "뮤지컬", "호출이 실패하는 줄거리", null);
        // 줄거리가 없는 공연은 매물이 있으면 장르와 관계없이 제목·장르·출연진으로 임베딩한다.
        performance(58013, "발라드 콘서트", "대중음악", null, null);
        performance(58014, "소개 없는 뮤지컬", "뮤지컬", null, null);
        jdbc.sql("UPDATE performance SET cast_names = '가수 하나' WHERE id = 58013").update();
        jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES (58013,58013,'2026-10-20 10:00:00',UTC_TIMESTAMP(6)),(58014,58014,'2026-10-20 10:00:00',UTC_TIMESTAMP(6))").update();
        listing(58013, 58013, "AVAILABLE");
        listing(58014, 58014, "AVAILABLE");
        when(embeddings.embed(argThat(t -> t != null && t.contains("실패")), any())).thenReturn(null);
        when(embeddings.embed(argThat(t -> t != null && !t.contains("실패")), any())).thenReturn(new float[] {0.5f, 0.5f, 0});

        job.run();

        assertThat(model(58010)).isEqualTo(MODEL);
        assertThat(model(58011)).isEqualTo(MODEL);
        assertThat(model(58012)).isNull();
        assertThat(model(58013)).isEqualTo(MODEL);
        assertThat(model(58014)).isEqualTo(MODEL);
        verify(embeddings).embed(argThat(t -> t.equals("발라드 콘서트 (대중음악). 출연: 가수 하나")), any());
        byte[] stored = jdbc.sql("SELECT synopsis_embedding FROM performance WHERE id = 58010").query(byte[].class).single();
        assertThat(OpenAiEmbeddingClient.fromBytes(stored)).containsExactly(0.5f, 0.5f, 0f);
        verify(embeddings).embed(argThat(t -> t.startsWith("새 줄거리 (뮤지컬). 새로 들어온 줄거리")), any());
    }

    private String model(long id) {
        return jdbc.sql("SELECT synopsis_embedding_model FROM performance WHERE id = :id").param("id", id)
                .query(String.class).list().getFirst();
    }
}
