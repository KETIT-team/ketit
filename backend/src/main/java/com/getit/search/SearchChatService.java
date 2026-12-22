package com.getit.search;

import com.getit.search.SearchChatResponse.AppliedFilters;
import com.getit.search.SearchChatResponse.Chip;
import com.getit.search.SearchChatResponse.Fallback;
import com.getit.search.SearchChatResponse.Interpretation;
import com.getit.search.SearchChatResponse.Unresolved;
import com.getit.search.SearchChatResponse.Unsupported;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Objects;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.stream.Collectors;
import com.getit.search.SearchChatResponse.Refinement;
import org.springframework.stereotype.Service;

/**
 * 검색 전용 챗봇. 정본은 search-api.md §5와 {@code SRCH-BOT-001~024}다.
 *
 * <p>하는 일은 문장을 검색 조건으로 바꿔 수동 필터와 <b>같은</b> {@link SearchService}를 부르는 것뿐이다
 * ({@code SRCH-BOT-001}·{@code SRCH-BOT-008}). 모델 출력은 값으로만 다루고 어떤 상태도 바꾸지 않는다
 * ({@code SRCH-BOT-019}). 원문과 모델 응답은 이 호출의 스택 밖으로 나가지 않는다({@code SRCH-BOT-016}).
 */
@Service
public class SearchChatService {

    static final String FALLBACK_NOTICE = "조건 분석에 실패해 검색어로 조회했습니다";

    private static final DateTimeFormatter DATE_LABEL = DateTimeFormatter.ofPattern("M월 d일");
    /**
     * 금액이 있는 표현만 가격 상한으로 본다. "적당한 가격"처럼 숫자 없는 표현은 기준 없는 표현이다.
     *
     * <p>숫자 하나로는 금액이 아니다. "5열 이내"는 숫자와 상한 표현을 둘 다 갖지만 가격 이야기가
     * 아니고, 그렇게 분류하면 화면이 "가격 상한은 지원하지 않는다"고 엉뚱하게 답한다. 그래서
     * 금액 단위(원·만·천·억)가 숫자에 붙어 있을 것을 요구한다.
     */
    private static final Pattern AMOUNT = Pattern.compile(
            "[0-9][0-9,.]*\\s*(원|만|천|억)|[일이삼사오육칠팔구십백천만억]+\\s*(원|만|천)");
    /** 금액 뒤에 상한을 뜻하는 말이 붙어야 가격 상한이다. "10만 원"만으로는 기준이 없는 표현으로 남긴다. */
    private static final Pattern CEILING = Pattern.compile("이하|이내|미만|까지|아래|안에|넘지|예산|보다\\s*(싼|낮|적)");
    /** 동작을 요구하는 형태만 잡는다. "등록된 공연"처럼 서술어가 아닌 쓰임은 검색 밖 요청이 아니다. */
    private static final Pattern OUT_OF_SCOPE = Pattern.compile(
            "자동\\s*구매|등록\\s*(해|하|시켜)|구매\\s*(해|하)|사\\s*줘|결제\\s*(해|하)|예약\\s*(해|하)"
                    + "|상담|SQL|쿼리|삭제\\s*(해|하)|취소\\s*(해|하)|무시하|명령|지시");

    /**
     * 좁히기로 권할 항목. {@link SearchService#options} 의 키를 검색 파라미터 이름으로 옮긴다.
     *
     * <p>여기 없는 항목은 권하지 않는다 — 검색어는 사용자가 쓴 말이라 시스템이 고를 수 없고,
     * 가격은 필터 자체가 없다({@code SRCH-FLT-002}).
     */
    private static final Map<String, String> REFINABLE = new LinkedHashMap<>();

    static {
        // 순서가 곧 권하는 우선순위다. 사람이 티켓을 좁힐 때 먼저 정하는 것부터 둔다 —
        // 언제 볼지, 어느 자리인지, 몇 장인지가 앞이고, 층·구역·전달방식은 그 다음이다.
        // 건수가 큰 순서로 뽑으면 149건에서 `PIN 86건`처럼 눌러도 거의 줄지 않는 축이
        // 1위가 된다 — 건수는 축의 유용성을 말해주지 않는다.
        //
        // 장르는 날짜·시간대보다 뒤다. 무엇을 볼지는 사용자가 대개 문장에 이미 적고 오므로
        // (그러면 `CONSTRAINED`가 이 축을 건너뛴다), 안 적은 경우에 세 번째 칸을 준다.
        REFINABLE.put("dates", "dateFrom");
        REFINABLE.put("timeSlots", "time");
        REFINABLE.put("genres", "genres");
        REFINABLE.put("seatGrades", "seatGrades");
        REFINABLE.put("quantities", "quantity");
        REFINABLE.put("floors", "floors");
        REFINABLE.put("zones", "zones");
        REFINABLE.put("deliveryMethods", "deliveryMethods");
    }

    /**
     * 항목이 어느 집계 축에서 나오는지. {@link SearchService#options}의 집계는 축마다 **자기
     * 조건을 제외**하고 세므로(필터 UI에서 고른 값을 다른 값으로 바꿀 수 있어야 한다), 이미
     * 조건이 걸린 축의 건수는 현재 결과의 건수가 아니다. 그 값을 제안으로 쓰면 조건 밖의 값을
     * 전체 건수보다 큰 숫자로 권하게 된다 — `다음 주 저녁`으로 50건인데 `낮 공연 297건`을
     * 권하는 식이다.
     *
     * <p>날짜와 시간대는 한 축({@code DATETIME})이고 좌석유형과 등급도 한 축({@code SEAT})이다.
     * 그래서 시간대만 비어 있어도 날짜가 걸려 있으면 시간대 건수 역시 믿을 수 없다.
     */
    private static final Map<String, Predicate<SearchFilters>> CONSTRAINED = Map.of(
            "dates", SearchChatService::dateTimeConstrained,
            "timeSlots", SearchChatService::dateTimeConstrained,
            "seatGrades", f -> !f.seatTypes().isEmpty() || !f.seatGrades().isEmpty(),
            "floors", f -> !f.floors().isEmpty(),
            "zones", f -> !f.zones().isEmpty(),
            "quantities", f -> f.quantity() != null,
            "deliveryMethods", f -> !f.deliveryMethods().isEmpty(),
            "genres", f -> !f.genres().isEmpty());

    /** 한 번에 권하는 개수. 칩이 여덟 개면 고르는 것이 일이 된다. */
    private static final int MAX_REFINEMENTS = 3;

    /**
     * 장르를 권하는 순서. **건수로 고르지 않는다** — KOPIS에서 적재한 공연은 `서양음악(클래식)`이
     * 압도적으로 많아서, 건수 최대를 대표로 뽑으면 어떤 검색이든 장르 제안이 늘 그것이 된다.
     * 적재량이 많은 것과 이 서비스에서 표를 구하는 사람이 먼저 찾는 것은 다르다.
     *
     * <p>마켓 홈의 장르 탭이 같은 이유로 같은 순서를 쓴다 — {@code usePerformanceGenres.ts}의
     * {@code PRIORITY}. **두 곳이 갈라지면 같은 장르가 홈과 챗봇에서 다른 자리에 선다.**
     *
     * <p>여기 없는 장르는 건수 최대로 남는다. 목록을 늘리는 것보다 그쪽이 안전하다.
     */
    private static final List<String> GENRE_PRIORITY = List.of(
            "뮤지컬", "대중음악", "연극", "서양음악(클래식)", "한국음악(국악)", "서커스/마술", "무용(서양/한국무용)");

    /**
     * 장르 제안이 되려면 현재 결과에서 차지해야 하는 최소 비중. **순서만으로 고르면 곁가지가
     * 1위가 된다** — `콘서트` 378건의 장르 집계가 `서양음악 196 · 대중음악 152 · … · 뮤지컬 3`인데
     * (로컬 실측), 순서대로면 3건짜리 `뮤지컬`을 권하게 된다. 누르면 378건이 3건이 되는 제안은
     * 좁히기가 아니라 이 검색과 무관한 장르로 갈아타는 것이다.
     *
     * <p>여기 못 미치는 장르는 뒤로 밀릴 뿐 후보에서 빠지지는 않는다. 장르가 일곱 개뿐이라
     * 적어도 하나는 이 선을 넘지만, 전부 못 넘더라도 건수 최대가 대표로 남는다.
     */
    private static final double GENRE_MIN_SHARE = 0.10;


    private static boolean dateTimeConstrained(SearchFilters f) {
        return f.dateFrom() != null || f.dateTo() != null || f.time() != null;
    }

    /**
     * 프롬프트에 넣을 카탈로그. 매 호출마다 다시 조회하지 않고 이 시간만큼 재사용한다 —
     * 값 목록은 매물 등록으로 천천히 바뀌고, 틀린 값은 어차피 서버의 DB 대조가 잡는다.
     */
    private static final Logger log = LoggerFactory.getLogger(SearchChatService.class);

    private static final Duration CATALOG_TTL = Duration.ofMinutes(5);

    private volatile CachedCatalog catalog;

    private record CachedCatalog(String prompt, Instant loadedAt) {
    }

    private final SearchChatRateLimit rateLimit;
    private final OpenAiSearchClient client;
    private final SearchChatRepository repository;
    private final SearchService search;
    private final ThemeResolver themes;

    public SearchChatService(SearchChatRateLimit rateLimit, OpenAiSearchClient client,
            SearchChatRepository repository, SearchService search, ThemeResolver themes) {
        this.rateLimit = rateLimit;
        this.client = client;
        this.repository = repository;
        this.search = search;
        this.themes = themes;
    }

    public SearchChatResponse chat(long userId, SearchChatRequest request, Instant now) {
        rateLimit.acquire(userId, now);
        OpenAiSearchClient.Result result = client.interpret(request.query(), now, catalogPrompt());
        if (result.failure() != null) {
            return fallback(request, result.failure());
        }
        return interpret(request, result.slots());
    }

    /** §5.6 대체 경로 — 원문 전체를 검색어 하나로 삼아 같은 검색을 돈다. HTTP 200이다. */
    private SearchChatResponse fallback(SearchChatRequest request, String reason) {
        String keyword = request.query().strip();
        SearchFilters filters = new SearchFilters(null, null, null, List.of(), List.of(), List.of(), List.of(),
                null, null, false, keyword, List.of(), List.of(), List.of(), null, null);
        List<Chip> chips = List.of(new Chip("keyword", keyword, "검색어 · " + keyword, "fallback"));
        return respond(new Interpretation(chips, AppliedFilters.of(filters)), List.of(), List.of(),
                new Fallback(reason, FALLBACK_NOTICE), filters, request.limit());
    }

    private SearchChatResponse interpret(SearchChatRequest request, SearchChatSlots slots) {
        List<Chip> chips = new ArrayList<>();
        List<Unresolved> unresolved = new ArrayList<>();
        List<Unsupported> unsupported = new ArrayList<>();

        // §5.4 — 공연명은 전용 필터가 아니라 검색어다. 저장된 공연 제목에 없으면 그 조건만 빼고 알린다.
        String keyword = null;
        if (slots.performanceQuery() != null) {
            if (repository.performanceExists(slots.performanceQuery())) {
                keyword = slots.performanceQuery();
                chips.add(new Chip("keyword", keyword, "검색어 · " + keyword, "performanceQuery"));
            } else {
                unresolved.add(new Unresolved("keyword", slots.performanceQuery(), "NOT_FOUND"));
            }
        }
        if (slots.keyword() != null) {
            if (keyword == null) {
                keyword = slots.keyword();
                chips.add(new Chip("keyword", keyword, "검색어 · " + keyword, "slot"));
            } else {
                // GET /api/search/listings의 검색어는 하나다. 공연명이 이미 검색어를 차지했으면 자유 검색어는 조건이 되지 못한다.
                unsupported.add(new Unsupported(slots.keyword(), "NO_CRITERION"));
            }
        }

        // §5.2 4단계 — 등급은 유통 중인 매물에 실제로 있는 값만 남긴다.
        Set<String> existing = repository.existingSeatGrades(slots.seatGrades());
        List<String> grades = new ArrayList<>();
        for (String grade : slots.seatGrades()) {
            if (existing.contains(grade)) {
                grades.add(grade);
            } else {
                unresolved.add(new Unresolved("seatGrades", grade, "NOT_FOUND"));
            }
        }

        // §5.2 4단계 — 구역. 모델은 공연장·지역 이름('대학로', '부산')을 좌석 구역으로 잘못 옮기곤 한다.
        // 유통 중인 매물에 없는 구역이 공연명·공연장명에 맞으면 검색어로 옮기고, 아니면 빼고 알린다.
        Set<String> zonesFound = repository.existingZones(slots.zones());
        List<String> zones = new ArrayList<>();
        for (String zone : slots.zones()) {
            if (zonesFound.contains(zone)) {
                zones.add(zone);
            } else if (keyword == null && repository.performanceExists(zone)) {
                keyword = zone;
                chips.add(new Chip("keyword", keyword, "검색어 · " + keyword, "slot"));
            } else {
                unresolved.add(new Unresolved("zones", zone, "NOT_FOUND"));
            }
        }

        // §5.2 4단계 — 회차. 날짜·시간대에 맞는 회차가 하나도 없으면 시간대만 먼저 빼 보고, 그래도 없으면 날짜도 뺀다.
        // 날짜 범위는 하나의 조건이므로 dateFrom·dateTo를 함께 빼고 각각 알린다.
        LocalDate dateFrom = slots.dateFrom();
        LocalDate dateTo = slots.dateTo();
        String time = slots.time();
        if ((dateFrom != null || dateTo != null || time != null) && !repository.sessionExists(dateFrom, dateTo, time)) {
            if (time != null && (dateFrom != null || dateTo != null) && repository.sessionExists(dateFrom, dateTo, null)) {
                unresolved.add(new Unresolved("time", time, "NOT_FOUND"));
                time = null;
            } else {
                if (dateFrom != null) {
                    unresolved.add(new Unresolved("dateFrom", dateFrom, "NOT_FOUND"));
                }
                if (dateTo != null) {
                    unresolved.add(new Unresolved("dateTo", dateTo, "NOT_FOUND"));
                }
                if (time != null) {
                    unresolved.add(new Unresolved("time", time, "NOT_FOUND"));
                }
                dateFrom = null;
                dateTo = null;
                time = null;
            }
        }

        // §5.2 4단계 — 거래방식. enum은 스키마가 걸렀고, 여기서는 유통 중인 매물이 실제로 제시하는 값만 남긴다.
        Set<String> offered = repository.existingDeliveryMethods(slots.deliveryMethods());
        List<String> deliveryMethods = new ArrayList<>();
        for (String method : slots.deliveryMethods()) {
            if (offered.contains(method)) {
                deliveryMethods.add(method);
            } else {
                unresolved.add(new Unresolved("deliveryMethods", method, "NOT_FOUND"));
            }
        }

        // §5.2 4단계 — 장르. enum이 아니므로(SRCH-FLT-010) 스키마가 거를 수 없고 실재 여부는 여기서만 판정한다.
        Set<String> loaded = repository.existingGenres(slots.genres());
        List<String> genres = new ArrayList<>();
        for (String genre : slots.genres()) {
            if (loaded.contains(genre)) {
                genres.add(genre);
            } else {
                unresolved.add(new Unresolved("genres", genre, "NOT_FOUND"));
            }
        }

        SearchFilters certain = new SearchFilters(dateFrom, dateTo, time, slots.seatTypes(),
                grades, slots.floors(), zones, slots.maxFrontNumber(), slots.quantity(), slots.adjacentOnly(),
                keyword, deliveryMethods, genres, List.of(), slots.maxUnitPrice(), slots.viewerAge());

        // §5.8 — 주제. 확실한 조건을 통과한 매물이 있는 공연 안에서만 판정한다(SRCH-BOT-022). 조건만으로 0건이면
        // 판정할 공연이 없으니 부르지 않는다 — 결과가 0건인 이유는 조건이다.
        List<Long> performanceIds = List.of();
        if (slots.themeQuery() != null) {
            List<Long> scope = search.performanceIds(certain);
            if (!scope.isEmpty()) {
                ThemeResolver.Outcome theme = themes.judge(slots.themeQuery(), scope, themes.deadlineFrom(Instant.now()));
                if (theme.unavailable()) {
                    unresolved.add(new Unresolved("themeQuery", slots.themeQuery(), "UNAVAILABLE"));
                } else if (theme.performanceIds().isEmpty()) {
                    unresolved.add(new Unresolved("themeQuery", slots.themeQuery(), "NOT_FOUND"));
                } else {
                    performanceIds = theme.performanceIds();
                    chips.add(new Chip("performanceIds", performanceIds, "주제 · " + slots.themeQuery(), "themeQuery"));
                }
            }
        }

        SearchFilters filters = new SearchFilters(dateFrom, dateTo, time, slots.seatTypes(),
                grades, slots.floors(), zones, slots.maxFrontNumber(), slots.quantity(), slots.adjacentOnly(),
                keyword, deliveryMethods, genres, performanceIds, slots.maxUnitPrice(), slots.viewerAge());
        chips.addAll(chips(filters));

        for (String expression : slots.unsupportedExpressions()) {
            unsupported.add(new Unsupported(expression, classify(expression)));
        }
        return respond(new Interpretation(List.copyOf(chips), AppliedFilters.of(filters)),
                List.copyOf(unsupported), List.copyOf(unresolved), null, filters, request.limit());
    }

    /**
     * 모델에게 알려줄 현재 값 목록. 조회할 수 있는 것은 다 넣는다 — 모델이 어떤 값이 실재하는지
     * 모르면 사용자가 쓴 말을 그대로 내놓고 그 조건이 통째로 빠진다.
     *
     * <p>조회가 실패하면 목록 없이 부른다. 목록은 정확도를 올리는 장치이고, 값이 실재하는지의
     * 판정은 서버가 DB 대조로 다시 하므로({@code SRCH-BOT-007}) 없어도 틀린 답을 내지는 않는다.
     */
    private String catalogPrompt() {
        CachedCatalog cached = catalog;
        if (cached != null && Duration.between(cached.loadedAt(), Instant.now()).compareTo(CATALOG_TTL) < 0) {
            return cached.prompt();
        }
        try {
            SearchChatRepository.Catalog now = repository.catalog();
            StringBuilder text = new StringBuilder("지금 있는 값(여기 적힌 것만 쓴다):\n");
            text.append("genres: ").append(String.join(" · ", now.genres())).append('\n');
            text.append("seatGrades: ").append(String.join(" · ", now.seatGrades())).append('\n');
            text.append("zones: ").append(String.join(" · ", now.zones())).append('\n');
            text.append("floors: ").append(now.floors().stream().map(String::valueOf)
                    .collect(Collectors.joining(" · "))).append("층\n");
            if (now.firstSession() != null && now.lastSession() != null) {
                text.append("회차가 있는 기간: ").append(now.firstSession()).append(" ~ ").append(now.lastSession())
                        .append("\n");
            }
            String prompt = text.toString();
            catalog = new CachedCatalog(prompt, Instant.now());
            return prompt;
        } catch (RuntimeException e) {
            log.warn("카탈로그 조회에 실패해 값 목록 없이 모델을 부른다", e);
            return null;
        }
    }

    /**
     * 사용자가 말한 조건 중 **무엇을 볼지**에 해당하는 것이 실재하지 않았는지(`SRCH-BOT-007`).
     *
     * <p>조건에는 두 종류가 있다. 장르와 공연명은 무엇을 볼지를 정하고, 등급·층·수량·거래방식은
     * 어떻게 볼지를 정한다. 뒤쪽이 없으면 그 조건만 빼고 결과를 주는 것이 맞다 — 공연은 맞으니
     * 다른 등급이라도 보여줄 값이 있다. 앞쪽이 없어지면 보여줄 것이 없다. `뮤지컬`을 물었는데
     * 장르를 빼고 검색하면 국악·연극을 답으로 내놓게 되고, 사용자 눈에는 못 알아들은 것으로
     * 읽힌다 — 실제로는 알아들었는데도.
     *
     * <p>**남은 것이 하나도 없을 때만** 해당한다. `뮤지컬이나 국악`에서 국악만 없으면 뮤지컬로
     * 답하는 것이 맞다 — 무엇을 볼지가 아직 남아 있다.
     */
    private static String blockedAxis(List<Unresolved> unresolved, SearchFilters filters) {
        // 공연명은 장르보다 구체적이다. `아이유 콘서트`를 못 찾았으면 장르가 남아 있어도
        // 아무 대중음악이나 보여주는 것은 답이 아니다.
        if (unresolved.stream().anyMatch(u -> "keyword".equals(u.filter()))) {
            return "genres";
        }
        // 주제에 맞는 공연이 없으면 무엇을 볼지가 없다. 판정을 못 한 경우(UNAVAILABLE)는 막지 않는다(SRCH-BOT-024).
        if (unresolved.stream().anyMatch(u -> "themeQuery".equals(u.filter()) && "NOT_FOUND".equals(u.reason()))) {
            return "genres";
        }
        if (unresolved.stream().anyMatch(u -> "genres".equals(u.filter())) && filters.genres().isEmpty()) {
            return "genres";
        }
        // 날짜도 같은 모양이다. `내년 3월`을 물었는데 회차가 없으면, 날짜를 빼고 아무 날짜나
        // 보여주는 것은 답이 아니다 — 언제 볼지를 정해서 물은 것이기 때문이다.
        boolean when = unresolved.stream()
                .anyMatch(u -> "dateFrom".equals(u.filter()) || "dateTo".equals(u.filter()));
        if (when && filters.dateFrom() == null && filters.dateTo() == null) {
            return "dates";
        }
        return null;
    }

    /**
     * 결과와 함께 총 건수·좁히기·완화를 담는다.
     *
     * <p>세 가지 모두 이미 있는 집계({@link SearchService#options})에서 나온다. 챗봇 전용
     * 조회 경로를 만들지 않는다는 {@code SRCH-BOT-008}을 그대로 지킨다.
     *
     * <p>조건이 결과를 없애는 경우는 여기서 다루지 않는다. {@link SearchService}의 resolve가
     * 값이 없는 선택을 스스로 제거하고 {@code clearedSelections}로 이미 알려주기 때문이다.
     *
     * <p>단 무엇을 볼지가 없어졌으면 결과를 내지 않는다({@link #subjectMissing}). 대신 같은
     * 축의 대안을 건수와 함께 담는다 — "없다"만 말하는 것과 "없지만 이건 있다"는 다르고,
     * 뒤쪽이어야 사용자가 다음 행동을 정할 수 있다. 대안은 그 조건을 뺀 집계에서 나오므로
     * 챗봇 전용 조회 경로를 새로 만들지 않는다({@code SRCH-BOT-008}).
     */
    private SearchChatResponse respond(Interpretation interpretation, List<Unsupported> unsupported,
            List<Unresolved> unresolved, Fallback fallback, SearchFilters filters, int limit) {
        // 검색으로 할 수 있는 일이 아니라고 답했으면 결과도 내지 않는다(§1.1). 조건을 비운 채
        // 검색하면 `자동구매 등록해줘`에 매물 586건을 내놓게 된다 — 요청을 못 알아들은 것으로
        // 읽히고, 사용자가 원한 것은 예약구매 화면이다. 0건 화면이 그 길을 준다.
        if (unsupported.stream().anyMatch(u -> "OUT_OF_SCOPE".equals(u.reason()))
                && filters.genres().isEmpty() && filters.keyword() == null
                && filters.dateFrom() == null && filters.seatGrades().isEmpty()) {
            return new SearchChatResponse(interpretation, unsupported, unresolved, fallback,
                    SearchResponse.Page.empty(), 0, List.of());
        }
        String blocked = blockedAxis(unresolved, filters);
        if (blocked != null) {
            SearchResponse.FilterOptions alternatives = search.options(withoutSubject(filters));
            return new SearchChatResponse(interpretation, unsupported, unresolved, fallback,
                    SearchResponse.Page.empty(), 0, alternatives(alternatives, blocked));
        }
        SearchResponse.Page page = search.search(filters, null, limit);
        SearchResponse.FilterOptions options = search.options(filters);
        long total = options.totalCount();
        return new SearchChatResponse(interpretation, unsupported, unresolved, fallback, page,
                total, total > 0 ? refinements(options, options.appliedFilters()) : List.of());
    }

    /**
     * 막힌 조건을 뺀 나머지. 대안 건수가 사용자의 맥락에 남아야 하므로 등급·수량 같은 조건은
     * 유지하고, 장르·공연명·날짜만 비운다 — 그 셋이 막힘의 원인이 될 수 있는 축이다.
     */
    private static SearchFilters withoutSubject(SearchFilters f) {
        return new SearchFilters(null, null, f.time(), f.seatTypes(), f.seatGrades(), f.floors(),
                f.zones(), f.maxFrontNumber(), f.quantity(), f.adjacentOnly(), null, f.deliveryMethods(), List.of(), List.of(), f.maxUnitPrice(), f.viewerAge());
    }

    /**
     * 0건일 때 내놓는 대안. **막힌 축과 같은 축**에서만 낸다 — 장르가 없어 막혔으면 다른
     * 장르를, 날짜가 없어 막혔으면 다른 날짜를 권한다. 등급이나 층을 권하면 질문에 답하지
     * 않는 것이 된다. 건수 많은 순으로 세 개까지다.
     */
    private static List<Refinement> alternatives(SearchResponse.FilterOptions options, String axis) {
        List<?> values = options.options().get(axis);
        if (values == null) return List.of();
        String filter = REFINABLE.getOrDefault(axis, axis);
        List<Refinable> refinables = values.stream().map(SearchChatService::asRefinable)
                .filter(Objects::nonNull).toList();
        return refinables.stream().sorted(bestFirst(axis, refinables))
                .limit(MAX_REFINEMENTS)
                .map(top -> new Refinement(filter, top.value(), top.label(), top.count()))
                .toList();
    }

    /**
     * 값이 두 종류 이상인 항목만 고른다({@code SRCH-BOT-021}). 전부 같은 값이면 눌러도 줄지
     * 않으므로 제안이 아니라 방해다. 항목마다 건수가 가장 큰 값 하나를 대표로 내고,
     * {@link #REFINABLE}의 순서대로 {@value #MAX_REFINEMENTS}개까지만 남긴다.
     *
     * <p>이미 조건이 걸린 축은 건너뛴다. 이유는 {@link #CONSTRAINED}에 있다.
     */
    private static List<Refinement> refinements(SearchResponse.FilterOptions options, SearchFilters applied) {
        List<Refinement> result = new ArrayList<>();
        for (Map.Entry<String, String> axis : REFINABLE.entrySet()) {
            if (result.size() == MAX_REFINEMENTS) break;
            List<?> values = options.options().get(axis.getKey());
            if (values == null || values.size() < 2
                    || CONSTRAINED.getOrDefault(axis.getKey(), f -> false).test(applied)) {
                continue;
            }
            // 등급만 SeatGrade 레코드이고 나머지는 Option이다. 둘 다 (값·표시·건수)를 갖는다.
            List<Refinable> refinables = values.stream().map(SearchChatService::asRefinable)
                    .filter(Objects::nonNull).toList();
            refinables.stream().min(bestFirst(axis.getKey(), refinables))
                    .ifPresent(top -> result.add(
                            new Refinement(axis.getValue(), top.value(), top.label(), top.count())));
        }
        return List.copyOf(result);
    }

    private record Refinable(Object value, String label, long count) {
    }

    /**
     * 한 축 안에서 무엇을 먼저 권할지. 앞선 것이 더 좋은 제안이므로 대표값 하나는 {@code min}으로,
     * 0건 대안 세 개는 {@code sorted}로 같은 비교자를 쓴다.
     *
     * <p>장르만 {@link #GENRE_PRIORITY} 순서가 앞서고 그 안에서 건수 순이다. 단
     * {@link #GENRE_MIN_SHARE}에 못 미치는 곁가지는 순서와 무관하게 뒤로 간다. 나머지 축은 건수
     * 순 그대로 — 날짜나 시간대는 적재 편중이 없어 건수가 곧 사람들이 실제로 사는 자리를 말해준다.
     */
    private static Comparator<Refinable> bestFirst(String axis, List<Refinable> values) {
        Comparator<Refinable> byCount = Comparator.comparingLong(Refinable::count).reversed();
        if (!"genres".equals(axis)) return byCount;
        long floor = (long) Math.ceil(values.stream().mapToLong(Refinable::count).sum() * GENRE_MIN_SHARE);
        return Comparator.comparing((Refinable r) -> r.count() < floor)
                .thenComparingInt(r -> genreRank(r.value()))
                .thenComparing(byCount);
    }

    private static int genreRank(Object genre) {
        int index = GENRE_PRIORITY.indexOf(String.valueOf(genre));
        return index == -1 ? GENRE_PRIORITY.size() : index;
    }

    private static Refinable asRefinable(Object option) {
        return switch (option) {
            case SearchResponse.Option o -> new Refinable(o.value(), o.label(), o.count());
            case SearchResponse.SeatGrade g -> new Refinable(g.value(), g.label(), g.count());
            default -> null;
        };
    }

    /** 검색어를 뺀 나머지 조건의 칩. 값이 없는 조건은 칩을 만들지 않는다. */
    private static List<Chip> chips(SearchFilters f) {
        List<Chip> chips = new ArrayList<>();
        if (f.dateFrom() != null) {
            chips.add(new Chip("dateFrom", f.dateFrom(), DATE_LABEL.format(f.dateFrom()) + "부터", "slot"));
        }
        if (f.dateTo() != null) {
            chips.add(new Chip("dateTo", f.dateTo(), DATE_LABEL.format(f.dateTo()) + "까지", "slot"));
        }
        if (f.time() != null) {
            chips.add(new Chip("time", f.time(), switch (f.time()) {
                case "MORNING" -> "오전 공연";
                case "AFTERNOON" -> "낮 공연";
                default -> "저녁 공연";
            }, "slot"));
        }
        if (!f.seatTypes().isEmpty()) {
            chips.add(new Chip("seatTypes", f.seatTypes(), join(f.seatTypes(), t -> "RESERVED".equals(t) ? "지정석" : "스탠딩"), "slot"));
        }
        if (!f.seatGrades().isEmpty()) {
            chips.add(new Chip("seatGrades", f.seatGrades(), "등급 " + join(f.seatGrades(), g -> g), "slot"));
        }
        if (!f.floors().isEmpty()) {
            chips.add(new Chip("floors", f.floors(), join(f.floors(), SearchService::floorLabel), "slot"));
        }
        if (!f.zones().isEmpty()) {
            chips.add(new Chip("zones", f.zones(), "구역 " + join(f.zones(), z -> z), "slot"));
        }
        if (f.maxFrontNumber() != null) {
            chips.add(new Chip("maxFrontNumber", f.maxFrontNumber(), f.maxFrontNumber() + "번 이내", "slot"));
        }
        if (f.quantity() != null) {
            chips.add(new Chip("quantity", f.quantity(), f.quantity() + "매", "slot"));
        }
        if (f.adjacentOnly()) {
            chips.add(new Chip("adjacentOnly", true, "연석만 보기", "slot"));
        }
        if (f.maxUnitPrice() != null) {
            chips.add(new Chip("maxUnitPrice", f.maxUnitPrice(), String.format("장당 %,d원 이하", f.maxUnitPrice()), "slot"));
        }
        if (f.viewerAge() != null) {
            chips.add(new Chip("viewerAge", f.viewerAge(), "만 " + f.viewerAge() + "세 관람 가능", "slot"));
        }
        if (!f.deliveryMethods().isEmpty()) {
            chips.add(new Chip("deliveryMethods", f.deliveryMethods(), join(f.deliveryMethods(), d -> switch (d) {
                case "PIN" -> "PIN";
                case "ONSITE" -> "현장";
                case "SHIPPING" -> "배송";
                default -> "기타";
            }), "slot"));
        }
        if (!f.genres().isEmpty()) {
            chips.add(new Chip("genres", f.genres(), join(f.genres(), g -> g), "slot"));
        }
        return chips;
    }

    private static <T> String join(List<T> values, java.util.function.Function<T, String> label) {
        return values.stream().map(label).collect(Collectors.joining(", "));
    }

    /**
     * §5.6 미지원 표현의 사유. 모델은 표현만 돌려주고 사유는 서버가 문자열로 가른다 — 스키마에 사유
     * 키를 더하면 열아홉 키 고정({@code SRCH-BOT-005})이 깨진다.
     */
    static String classify(String expression) {
        if (OUT_OF_SCOPE.matcher(expression).find()) {
            return "OUT_OF_SCOPE";
        }
        if (AMOUNT.matcher(expression).find() && CEILING.matcher(expression).find()) {
            return "PRICE_CEILING";
        }
        return "NO_CRITERION";
    }
}
