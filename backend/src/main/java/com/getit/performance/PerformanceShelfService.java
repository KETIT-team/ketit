package com.getit.performance;

import com.getit.common.error.ApiException;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.page.Cursor;
import com.getit.common.page.CursorCodec;
import com.getit.performance.dto.ViewedPerformanceResponse;
import com.getit.performance.dto.WishedPerformanceResponse;
import com.getit.search.SearchResponse.ListingRollup;
import com.getit.search.SearchService;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 내 공연 선반 — 최근 본 공연({@code PERF-VIEW-004})과 찜({@code PERF-WISH-001~003}).
 *
 * <p>두 목록을 한 서비스에 둔 이유는 같은 세 가지를 같은 방식으로 붙이기 때문이다 —
 * 공연 정보, 매물 집계, 찜 여부. 집계는 {@link SearchService#rollupByPerformance}를 그대로
 * 쓴다. 건수·최저가를 여기서 다시 계산하면 공연 목록과 다른 숫자가 나온다({@code PERF-BROWSE-001}).
 *
 * <p>두 목록의 규칙이 갈리는 곳은 하나뿐이다. <b>찜은 매물이 0건이어도 남기고, 공연 기간이
 * 끝난 것만 뺀다</b>({@code PERF-WISH-003}). 최근 본 공연은 서버가 아무것도 빼지 않는다 — 본
 * 것을 못 봤다고 할 수는 없다. 빠지는 것은 회원이 직접 지운 공연뿐이다({@code PERF-VIEW-008}).
 */
@Service
public class PerformanceShelfService {

    /**
     * 한 페이지의 기본 크기와 상한. 메인 화면의 가로 스크롤 한 줄에 스무 장이면 충분하다.
     * 상한이 공통 규약(100, trade-api.md §1.3)보다 작은 것은 한 줄마다 매물 집계를 붙이기
     * 때문이며, 그 너머는 커서로 이어 받는다.
     */
    static final int DEFAULT_LIMIT = 20;
    static final int MAX_LIMIT = 50;

    private final PerformanceRepository performances;
    private final PerformanceViewRepository views;
    private final PerformanceWishJpaRepository wishes;
    private final SearchService searchService;
    private final CursorCodec cursorCodec;

    public PerformanceShelfService(PerformanceRepository performances, PerformanceViewRepository views,
            PerformanceWishJpaRepository wishes, SearchService searchService, CursorCodec cursorCodec) {
        this.performances = performances;
        this.views = views;
        this.wishes = wishes;
        this.searchService = searchService;
        this.cursorCodec = cursorCodec;
    }

    /**
     * 본인이 최근에 본 공연. 공연마다 한 줄이고 최근 순이다({@code PERF-VIEW-004}).
     * 커서로 끝까지 이어 받는다({@code PERF-VIEW-007}).
     */
    @Transactional(readOnly = true)
    public ViewedPerformanceResponse recentlyViewed(long userId, String rawCursor, Integer rawLimit) {
        int limit = requireLimit(rawLimit);
        Cursor after = cursorCodec.decode(rawCursor);
        List<PerformanceViewRepository.ViewedRow> fetched = views.recentlyViewed(userId, after, limit + 1);
        boolean hasNext = fetched.size() > limit;
        List<PerformanceViewRepository.ViewedRow> rows = hasNext ? fetched.subList(0, limit) : fetched;
        Map<Long, Performance> found = byId(rows.stream().map(PerformanceViewRepository.ViewedRow::performanceId).toList());
        Map<Long, ListingRollup> rollups = searchService.rollupByPerformance(found.keySet());
        Set<Long> wished = new HashSet<>(found.isEmpty()
                ? List.of()
                : wishes.findWishedPerformanceIds(userId, found.keySet()));

        List<ViewedPerformanceResponse.Item> items = rows.stream()
                .filter(row -> found.containsKey(row.performanceId()))
                .map(row -> ViewedPerformanceResponse.Item.of(
                        found.get(row.performanceId()),
                        rollups.getOrDefault(row.performanceId(), ListingRollup.EMPTY),
                        row.viewedAt(),
                        wished.contains(row.performanceId())))
                .toList();
        // 커서는 응답에 실린 마지막 항목이 아니라 읽은 마지막 행에서 만든다. 둘은 공연 행이
        // 없을 때만 갈리는데, 그때 항목 쪽으로 잡으면 빠진 행을 다음 페이지가 다시 읽는다.
        String nextCursor = hasNext
                ? cursorCodec.encode(new Cursor(rows.getLast().viewedAt(), rows.getLast().performanceId()))
                : null;
        return new ViewedPerformanceResponse(items, nextCursor, hasNext);
    }

    /**
     * 최근 본 목록에서 그 공연을 지운다({@code PERF-VIEW-008}). 조회 기록은 그대로라 인기 순위가
     * 바뀌지 않는다. 본 적이 없거나 없는 공연이어도 성공이다 — 목록에 없다는 결과가 요청과 같다.
     */
    @Transactional
    public void hideViewed(long userId, long performanceId, Instant now) {
        views.hide(userId, performanceId, now);
    }

    /** 최근 본 목록을 전부 지운다({@code PERF-VIEW-008}). 조회 기록은 그대로다. */
    @Transactional
    public void hideAllViewed(long userId, Instant now) {
        views.hideAll(userId, now);
    }

    /** 찜한다({@code PERF-WISH-001}). 존재 확인과 삽입을 DB 한 문장으로 처리해 동시 요청도 성공한다. */
    @Transactional
    public void wish(long userId, long performanceId, Instant now) {
        requirePerformance(performanceId);
        wishes.insertIfAbsent(userId, performanceId, now);
    }

    /** 내가 찜한 공연 식별자 전체. 목록 화면이 하트를 겹쳐 그리는 근거다. */
    @Transactional(readOnly = true)
    public List<Long> wishedIds(long userId) {
        return wishes.findAllPerformanceIds(userId);
    }

    /**
     * 그 공연을 찜했는가.
     *
     * <p>공연 상세 응답에 이 값을 얹지 않고 별도 경로로 둔 이유는, 공연 상세가 공개 읽기이고
     * <b>응답이 토큰 유무에 따라 달라지지 않는다</b>는 규칙을 지키기 때문이다
     * ({@link com.getit.common.security.SecurityConfig}). 회원별로 갈리는 값은 회원 전용
     * 경로에서 준다.
     */
    @Transactional(readOnly = true)
    public boolean isWished(long userId, long performanceId) {
        requirePerformance(performanceId);
        return wishes.existsByUserIdAndPerformanceId(userId, performanceId);
    }

    /** 찜을 해제한다. 애초에 찜하지 않았어도 성공이다 — 결과가 요청과 같다. */
    @Transactional
    public void unwish(long userId, long performanceId) {
        requirePerformance(performanceId);
        wishes.deleteByUserIdAndPerformanceId(userId, performanceId);
    }

    /**
     * 찜 목록. 찜한 순서(최근 먼저)이며 <b>공연 기간이 끝난 공연만</b> 뺀다({@code PERF-WISH-003}).
     * 커서로 끝까지 이어 받는다({@code PERF-WISH-004}).
     *
     * <p>끝난 공연의 찜 행을 지우지 않는다. 기간은 배치가 다시 읽어 고칠 수 있고
     * ({@code PERF-BATCH-011}), 사용자가 지우지 않은 것을 서버가 지우면 되돌릴 수 없다.
     * 거르는 것은 쿼리가 한다 — 페이지를 자른 뒤에 거르면 페이지가 짧아진다.
     */
    @Transactional(readOnly = true)
    public WishedPerformanceResponse wished(long userId, String rawCursor, Integer rawLimit, LocalDate today) {
        int limit = requireLimit(rawLimit);
        Cursor after = cursorCodec.decode(rawCursor);
        PageRequest page = PageRequest.of(0, limit + 1);
        List<PerformanceWish> fetched = after == null
                ? wishes.findListed(userId, today, page)
                : wishes.findListedAfter(userId, today, after.createdAt(), after.id(), page);
        boolean hasNext = fetched.size() > limit;
        List<PerformanceWish> rows = hasNext ? fetched.subList(0, limit) : fetched;
        Map<Long, Performance> found = byId(rows.stream().map(PerformanceWish::getPerformanceId).toList());
        Map<Long, ListingRollup> rollups = searchService.rollupByPerformance(found.keySet());

        List<WishedPerformanceResponse.Item> items = new ArrayList<>();
        for (PerformanceWish wish : rows) {
            Performance performance = found.get(wish.getPerformanceId());
            if (performance == null) {
                continue;
            }
            items.add(WishedPerformanceResponse.Item.of(
                    performance,
                    rollups.getOrDefault(performance.getId(), ListingRollup.EMPTY),
                    wish.getCreatedAt()));
        }
        String nextCursor = hasNext
                ? cursorCodec.encode(new Cursor(rows.getLast().getCreatedAt(), rows.getLast().getId()))
                : null;
        return new WishedPerformanceResponse(items, nextCursor, hasNext);
    }

    private Map<Long, Performance> byId(List<Long> performanceIds) {
        if (performanceIds.isEmpty()) {
            return Map.of();
        }
        return performances.findAllById(performanceIds).stream()
                .collect(Collectors.toMap(Performance::getId, Function.identity()));
    }

    private void requirePerformance(long performanceId) {
        if (!performances.existsById(performanceId)) {
            throw PerformanceErrors.performanceNotFound();
        }
    }

    private int requireLimit(Integer rawLimit) {
        int limit = rawLimit == null ? DEFAULT_LIMIT : rawLimit;
        if (limit < 1 || limit > MAX_LIMIT) {
            throw ApiException.validation(List.of(new FieldErrorItem(
                    "limit", "RANGE", "조회 개수는 1 이상 " + MAX_LIMIT + " 이하로 입력해 주세요.")));
        }
        return limit;
    }
}
