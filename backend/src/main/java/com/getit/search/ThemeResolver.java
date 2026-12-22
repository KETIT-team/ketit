package com.getit.search;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 조건을 통과한 공연 안에서 줄거리·분위기·주제에 맞는 공연을 판정한다(search-api.md §5.8,
 * {@code SRCH-BOT-022}~{@code 024}).
 *
 * <p>주제는 사용자가 말한 조건이지만 DB 필드로 거를 수 없어서 모델이 줄거리를 읽고 판정한다. 확실한
 * 조건(날짜·가격·장르 등)은 먼저 SQL로 걸러 범위({@code scope})로 받는다. 범위가 {@code judgeAll}개
 * 이하면 전부 판정하고, 넘을 때만 주제어 임베딩으로 후보를 줄인다 — 임베딩은 판정할 대상이 너무 많을 때
 * 줄이는 용도다. 전체 공연에서 임베딩 상위를 먼저 뽑던 때는 맞는 공연이 후보 밖으로 잘렸다(개발 서버
 * "애절한 사랑": 두 도시 이야기 28위).
 *
 * <p>벡터 저장소를 두지 않는다. 임베딩된 공연은 수천 건 이하라 메모리에서 전수 비교해도 몇 ms다.
 */
@Component
public class ThemeResolver {
    private static final Logger log = LoggerFactory.getLogger(ThemeResolver.class);
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);
    /**
     * 범위가 클 때 임베딩으로 남기는 후보 수. 줄거리(STORY), 소개 문구(INTRO), 제목·출연진만 있는 공연을 세 묶음으로
     * 따로 뽑는다 — 섞으면 제목에 "사랑"이 든 공연이나 "사랑·감동"이 가득한 홍보 문구가 줄거리를 밀어낸다(개발
     * 서버 "애절한 사랑": 두 도시 이야기가 소개 문구 428건을 넣은 뒤 146위). 평가 세트 후보 재현율(10개 상한)이
     * 섞어 뽑기 87%, 세 묶음 92%(트로트 제외 97%)였다(2026-09-26, 로컬 복제 DB).
     */
    private static final int PER_KIND_CANDIDATES = 40;
    /**
     * 주제어의 음악 스타일 → {@code performance.style_tag}. 제목에 스타일이 없는 콘서트("장윤정 라이브 콘서트")는
     * 임베딩으로 후보가 되지 못해, 그 태그가 붙은 공연을 네 번째 묶음으로 넣는다. 고르는 일은 여전히 재정렬이 한다.
     */
    private static final Map<String, Pattern> STYLES = Map.of(
            "트로트", Pattern.compile("트로트|트롯|성인가요"),
            "발라드", Pattern.compile("발라드"),
            "록·밴드", Pattern.compile("록|락|밴드"),
            "힙합", Pattern.compile("힙합|랩"),
            "재즈", Pattern.compile("재즈|(?i)jazz"),
            "아이돌", Pattern.compile("아이돌|(?i)k-?pop|케이팝"),
            "인디·포크", Pattern.compile("인디|포크|어쿠스틱"));
    private static final int STYLE_CANDIDATES = 40;
    private static final int STYLE_TITLE_CANDIDATES = 20;
    /** 판정 결과로 담는 공연 수 상한. 공연 집합 필터의 상한({@code SRCH-FLT-011})과 같다. */
    static final int MAX_PERFORMANCES = 30;
    /** 후보 설명 길이. 200자에서는 후보 100개 안팎의 재정렬이 판정 마감(4초)을 넘겨 주제가 빠졌다(2026-09-27 실측). */
    private static final int DESCRIPTION_CHARS = 120;
    private static final Pattern PAREN = Pattern.compile("\\([^()]*\\)");
    private static final Pattern BRACKET = Pattern.compile("\\[[^\\[\\]]*\\]");

    /** {@code kind}: {@code STORY}(줄거리), {@code INTRO}(소개 문구), {@code TITLE}(제목·출연진만). */
    record Entry(long performanceId, String title, String genre, String description, String kind, String style, float[] vector) {
    }

    /** {@code performanceIds}가 비었으면 맞는 공연이 없다(NOT_FOUND). {@code unavailable}이면 판정을 못 했다. */
    record Outcome(List<Long> performanceIds, boolean unavailable) {
        static final Outcome UNAVAILABLE = new Outcome(List.of(), true);
    }

    private final JdbcClient jdbc;
    private final OpenAiEmbeddingClient embeddings;
    private final OpenAiSearchClient model;
    private final Duration deadline;
    private int judgeAll;
    private volatile Cached cache;
    /**
     * 주제어 임베딩을 기억한다. GMS 임베딩 한 번이 2.2~2.5초로 판정 시간의 절반이었다(2026-09-27 실측, 재정렬은
     * 1.0~2.4초). 같은 주제어가 다시 오면 그만큼 빠진다. 벡터 하나 12KB, 500개면 6MB.
     */
    private final Map<String, float[]> themeVectors = java.util.Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, float[]> eldest) {
            return size() > 500;
        }
    });

    private record Cached(List<Entry> entries, Instant loadedAt) {
    }

    public ThemeResolver(JdbcClient jdbc, OpenAiEmbeddingClient embeddings, OpenAiSearchClient model,
            @Value("${getit.search.theme.deadline:PT9S}") Duration deadline,
            @Value("${getit.search.theme.judge-all:40}") int judgeAll) {
        this.jdbc = jdbc;
        this.embeddings = embeddings;
        this.model = model;
        this.deadline = deadline;
        this.judgeAll = judgeAll;
    }

    Instant deadlineFrom(Instant start) {
        return start.plus(deadline);
    }

    /** {@code scope}(조건을 통과한 매물이 있는 공연) 안에서 {@code theme}에 맞는 공연을 고른다. 재시도하지 않는다. */
    Outcome judge(String theme, Collection<Long> scope, Instant until) {
        if (scope.isEmpty()) return new Outcome(List.of(), false);
        boolean small = scope.size() <= judgeAll;
        List<Entry> candidates;
        if (small) {
            candidates = describe(scope);
        } else {
            float[] query = themeVectors.get(theme);
            if (query == null) {
                query = embeddings.embed(theme, remaining(until));
                if (query == null) return Outcome.UNAVAILABLE;
                themeVectors.put(theme, query);
            }
            // 색인이 비었으면(임베딩 모델을 바꾼 직후, 색인을 읽지 못한 때) 맞는 공연이 없는 게 아니라 아직 모르는 것이다.
            if (inScope(Set.copyOf(scope)).isEmpty()) return Outcome.UNAVAILABLE;
            candidates = nearest(query, Set.copyOf(scope), theme);
        }
        if (candidates.isEmpty()) return new Outcome(List.of(), false);

        List<String> listing = candidates.stream().map(e -> e.title() + " (" + e.genre() + (e.style() == null ? "" : " · " + e.style()) + "): "
                + (e.description().length() > DESCRIPTION_CHARS ? e.description().substring(0, DESCRIPTION_CHARS) : e.description()))
                .toList();
        List<Integer> order = model.rank(theme, listing, remaining(until));
        if (order == null) return Outcome.UNAVAILABLE;

        // 후보에서는 같은 작품의 지역별 공연을 하나만 남겼다. 고른 작품의 나머지 공연도 매물이 있으니 함께 담는다.
        Set<String> works = new LinkedHashSet<>();
        order.forEach(i -> works.add(work(candidates.get(i).title())));
        List<Entry> pool = small ? candidates : inScope(Set.copyOf(scope));
        Set<Long> picked = new LinkedHashSet<>();
        for (String w : works) {
            pool.stream().filter(e -> work(e.title()).equals(w)).forEach(e -> picked.add(e.performanceId()));
        }
        return new Outcome(picked.stream().limit(MAX_PERFORMANCES).toList(), false);
    }

    /** 범위가 클 때 — 주제어와 가까운 공연을 줄거리·소개 문구·제목 묶음마다 따로 뽑는다. 작품이 같으면 하나만 남긴다. */
    private List<Entry> nearest(float[] query, Set<Long> scope, String theme) {
        Map<Entry, Double> score = new IdentityHashMap<>();
        List<Entry> scoped = inScope(scope);
        scoped.forEach(e -> score.put(e, cosine(query, e.vector())));
        Comparator<Entry> similar = Comparator.comparingDouble(e -> -score.get(e));
        Set<String> styles = STYLES.entrySet().stream().filter(e -> e.getValue().matcher(theme).find())
                .map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
        List<Entry> styled = distinctWorks(scoped.stream().filter(e -> styles.contains(e.style())).sorted(similar).toList(),
                STYLE_CANDIDATES);
        // 음악 스타일 질문은 줄거리·소개 문구가 근거가 아니다. 태그 묶음과 제목 묶음 일부만 넘겨 재정렬을 마감 안에 둔다 —
        // 전체 범위에서 네 묶음(160개)을 넘기면 "트로트 공연"이 판정 마감을 넘겨 주제가 빠졌다(2026-09-27 실측 6~7초).
        List<String> kinds = styles.isEmpty() ? List.of("STORY", "INTRO", "TITLE") : List.of("TITLE");
        int perKind = styles.isEmpty() ? PER_KIND_CANDIDATES : STYLE_TITLE_CANDIDATES;
        List<Entry> byKind = kinds.stream()
                .flatMap(kind -> distinctWorks(scoped.stream().filter(e -> e.kind().equals(kind)).sorted(similar).toList(),
                        perKind).stream())
                .toList();
        return distinctWorks(Stream.concat(styled.stream(), byKind.stream()).sorted(similar).toList(), Integer.MAX_VALUE);
    }

    private static List<Entry> distinctWorks(List<Entry> ranked, int limit) {
        Set<String> seen = new LinkedHashSet<>();
        List<Entry> out = new ArrayList<>();
        for (Entry e : ranked) {
            if (out.size() == limit) break;
            if (seen.add(work(e.title()))) out.add(e);
        }
        return out;
    }

    /** 지역·회차 표기(`[대구]`·`(앵콜)`)를 뗀 작품 이름. */
    static String work(String title) {
        // `[고양 (앵콜) ]`처럼 겹친 표기가 있어 둥근 괄호를 먼저 뗀다.
        String plain = BRACKET.matcher(PAREN.matcher(title).replaceAll(" ")).replaceAll(" ");
        return plain.replaceAll("\\s+", " ").strip();
    }

    private List<Entry> inScope(Set<Long> scope) {
        return entries().stream().filter(e -> scope.contains(e.performanceId())).toList();
    }

    private static Duration remaining(Instant until) {
        return Duration.between(Instant.now(), until);
    }

    /** 범위가 작을 때 — 임베딩이 없는 공연도 제목·출연진으로 판정 대상에 넣는다. */
    private List<Entry> describe(Collection<Long> ids) {
        return jdbc.sql("SELECT id, title, genre, synopsis, synopsis_kind, style_tag, cast_names FROM performance WHERE id IN (:ids) ORDER BY id")
                .param("ids", ids)
                .query((rs, n) -> entry(rs, null))
                .list();
    }

    private List<Entry> entries() {
        Cached cached = cache;
        if (cached != null && Duration.between(cached.loadedAt(), Instant.now()).compareTo(CACHE_TTL) < 0) {
            return cached.entries();
        }
        try {
            // 설정된 모델과 이름이 같은 벡터만 쓴다 — 다른 모델의 벡터와는 비교가 성립하지 않는다(PERF-SYNOP-004).
            List<Entry> loaded = jdbc.sql("""
                            SELECT id, title, genre, synopsis, synopsis_kind, style_tag, cast_names, synopsis_embedding FROM performance
                            WHERE synopsis_embedding_model = :model
                            """)
                    .param("model", embeddings.model())
                    .query((rs, n) -> entry(rs, OpenAiEmbeddingClient.fromBytes(rs.getBytes("synopsis_embedding"))))
                    .list();
            cache = new Cached(List.copyOf(loaded), Instant.now());
            return cache.entries();
        } catch (RuntimeException e) {
            log.warn("줄거리 색인을 읽지 못해 주제 해석을 건너뛴다", e);
            return new ArrayList<>();
        }
    }

    private static Entry entry(java.sql.ResultSet rs, float[] vector) throws java.sql.SQLException {
        String synopsis = rs.getString("synopsis");
        return new Entry(rs.getLong("id"), rs.getString("title"), rs.getString("genre"),
                describe(synopsis, rs.getString("cast_names")), synopsis == null ? "TITLE" : rs.getString("synopsis_kind"),
                rs.getString("style_tag"), vector);
    }

    /** 재정렬 후보에 보이는 설명. 줄거리가 없는 음악 공연은 출연진을 보인다 — 모델이 아티스트로 판단한다. */
    private static String describe(String synopsis, String cast) {
        if (synopsis != null) return synopsis;
        return cast == null ? "(소개 없음)" : "출연: " + cast;
    }

    /** 임베딩 작업이 새 벡터를 썼다. 다음 요청이 다시 읽는다. */
    void invalidate() {
        cache = null;
        themeVectors.clear();
    }

    private static double cosine(float[] a, float[] b) {
        if (a.length != b.length) return -1;
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na == 0 || nb == 0 ? -1 : dot / Math.sqrt(na * nb);
    }
}
