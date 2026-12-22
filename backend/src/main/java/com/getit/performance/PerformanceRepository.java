package com.getit.performance;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * {@code performance} 저장소.
 *
 * <p>사용자 요청 경로에서는 읽기만 한다. 쓰기는 KOPIS 야간 적재 배치가 소유한다
 * ({@code PERF-BATCH-001}).
 */
public interface PerformanceRepository extends JpaRepository<Performance, Long> {

    Optional<Performance> findByKopisId(String kopisId);

    /**
     * 주어진 식별자 중 이미 카탈로그에 있는 것만 돌려준다({@code PERF-BATCH-010}).
     *
     * <p>목록 한 페이지(100건)를 질의 한 번으로 거르려고 IN을 쓴다. 식별자마다 존재 확인을
     * 하면 페이지당 100번을 묻게 된다.
     */
    @Query("SELECT p.kopisId FROM Performance p WHERE p.kopisId IN :kopisIds")
    List<String> findKnownKopisIds(@Param("kopisIds") Collection<String> kopisIds);

    /**
     * 갱신 패스가 다시 읽을 공연을 오래된 것부터 돌려준다({@code PERF-BATCH-011}).
     *
     * <p>종료된 공연은 값이 바뀌어도 쓸모가 없고, 지평 밖에서 시작하는 공연은 아직 급하지
     * 않다. 둘 다 호출 예산을 쓰지 않는다. 동률일 때 순서가 흔들리면 같은 공연만 반복해서
     * 읽힐 수 있으므로 식별자로 한 번 더 정렬한다.
     */
    @Query("""
            SELECT p.kopisId
            FROM Performance p
            WHERE p.endsOn >= :runDate
              AND p.startsOn <= :horizon
            ORDER BY p.lastSyncedAt ASC, p.id ASC
            """)
    List<String> findRefreshTargets(
            @Param("runDate") LocalDate runDate,
            @Param("horizon") LocalDate horizon,
            Pageable pageable);

    /**
     * 적재된 장르와 그 장르의 공연 수({@code PERF-BROWSE-003}).
     *
     * <p><b>축이 공연이다.</b> 검색의 장르 옵션은 매물 수를 세지만({@code SRCH-FLT-010}) 마켓
     * 목록의 단위는 공연이므로({@code PERF-BROWSE-001}) 여기서는 공연을 센다. 두 화면이 같은
     * 장르에 대해 다른 숫자를 보이는 것은 정상이고, 그 숫자가 각 목록의 실제 건수와 같다.
     *
     * <p>{@code hasAvailableListings}가 참이면 거래 가능한 매물이 있는 공연만 센다 —
     * {@link #search}의 EXISTS와 <b>같은 술어</b>여야 탭의 건수와 목록의 길이가 맞는다.
     *
     * <p>장르가 비어 있는 공연은 담지 않는다. KOPIS가 장르를 주지 않은 건이며, 고를 수 없는
     * 칩을 만들 이유가 없다.
     */
    @Query("""
            SELECT p.genre AS genre, COUNT(p) AS performanceCount
            FROM Performance p
            WHERE p.genre IS NOT NULL AND p.genre <> ''
              AND (:hasAvailableListings = FALSE OR EXISTS (
                    SELECT 1
                    FROM Listing l, PerformanceSession s
                    WHERE l.sessionId = s.id
                      AND s.performanceId = p.id
                      AND l.status = 'AVAILABLE'
                      AND l.deletedAt IS NULL
              ))
            GROUP BY p.genre
            ORDER BY COUNT(p) DESC, p.genre ASC
            """)
    List<GenreCount> countByGenre(@Param("hasAvailableListings") boolean hasAvailableListings);

    /** 장르 한 줄. 프로젝션 인터페이스라 DTO 변환은 서비스가 한다. */
    interface GenreCount {
        String getGenre();

        long getPerformanceCount();
    }

    /**
     * PERF-BROWSE-001의 {@code hasAvailableListings}는 페이지를 채우기 전에 걸러야 하므로
     * SQL에 들어간다. 조회한 페이지에서 사후 필터링하면 20건을 요청하고 3건을 받는다.
     *
     * <p>EXISTS 안의 술어는 {@code SRCH-FLT-006}이고 그 정본 표현은
     * {@code SearchRepository.AVAILABLE}이다. 여기는 JPQL이라 그 상수를 끼워 넣을 수 없어
     * 같은 규칙을 JPQL로 옮겨 적었다 — 한쪽만 고치면 공연 카드에 보이는 건수와 실제 매물 목록이
     * 어긋난다. {@code PerformanceListingBrowseIntegrationTest}가 두 경로의 일치를 지킨다.
     */
    @Query("""
            SELECT p
            FROM Performance p
            WHERE (:q IS NULL OR LOWER(p.title) LIKE LOWER(CONCAT('%', :q, '%')) ESCAPE '!')
              AND (:genre IS NULL OR p.genre = :genre)
              AND (:startsFrom IS NULL OR p.endsOn >= :startsFrom)
              AND (:startsTo IS NULL OR p.startsOn <= :startsTo)
              AND (:hasAvailableListings = FALSE OR EXISTS (
                    SELECT 1
                    FROM Listing l, PerformanceSession s
                    WHERE l.sessionId = s.id
                      AND s.performanceId = p.id
                      AND l.status = 'AVAILABLE'
                      AND l.deletedAt IS NULL
              ))
              AND (
                    :cursorStartsOn IS NULL
                    OR p.startsOn > :cursorStartsOn
                    OR (p.startsOn = :cursorStartsOn AND p.id > :cursorId)
              )
            ORDER BY p.startsOn ASC, p.id ASC
            """)
    List<Performance> search(
            @Param("q") String q,
            @Param("genre") String genre,
            @Param("startsFrom") LocalDate startsFrom,
            @Param("startsTo") LocalDate startsTo,
            @Param("hasAvailableListings") boolean hasAvailableListings,
            @Param("cursorStartsOn") LocalDate cursorStartsOn,
            @Param("cursorId") Long cursorId,
            Pageable pageable);
}
