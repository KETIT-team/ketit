package com.getit.matching;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * 매칭이 보는 매물 한 행. {@code listing}의 쓰기 소유자는 BE-3이고 여기서는 매칭에 필요한
 * 컬럼만 읽는다 — 엔티티를 만들면 BE-3의 매물 티켓과 충돌한다.
 *
 * <p>판매자 평점을 조인해 함께 싣는 이유는 상세 매칭이 후보마다 그 값을 보기 때문이다. 후보
 * 개수만큼 조회를 더 하면 N+1이 되고, 그 사이 평점이 바뀌면 같은 실행 안에서 판정이 달라진다.
 *
 * @param sellerReviewScore 판매자 평균 평점. 후기가 없으면 {@code null}이며 이는 "무제한"이
 *                          아니라 <b>불일치</b>다({@code AP-MATCH-006})
 * @param dutch             더치 매물의 하락 파라미터. 일반 매물은 {@code null}
 */
public record ListingRow(
        Long id,
        Long sellerId,
        Long sessionId,
        String type,
        int quantity,
        String seatType,
        String seatGrade,
        Integer floor,
        String zone,
        Integer rowNoNum,
        List<Integer> entryNumbers,
        List<Integer> seatNumbers,
        boolean sellerAttestedAdjacent,
        List<String> delivery,
        Integer price,
        Instant createdAt,
        java.math.BigDecimal sellerReviewScore,
        DutchParams dutch) {

    public ListingRow {
        entryNumbers = entryNumbers == null ? List.of() : List.copyOf(entryNumbers);
        seatNumbers = seatNumbers == null ? List.of() : List.copyOf(seatNumbers);
        delivery = delivery == null ? List.of() : List.copyOf(delivery);
    }

    public boolean isDutch() {
        return dutch != null;
    }

    /**
     * 앞번호 상한과 비교할 번호들. 좌석유형에 따라 보는 컬럼이 다르다 — 지정석은 좌석번호,
     * 스탠딩은 입장번호다(ERD §3.6: 한 컬럼의 의미가 좌석유형에 따라 바뀌지 않게 분리했다).
     */
    public List<Integer> frontNumbers() {
        return Objects.equals("STANDING", seatType) ? entryNumbers : seatNumbers;
    }

    /**
     * 더치 매물의 하락 파라미터.
     *
     * @param startPrice      시작가
     * @param floorPrice      하한가. 여기 도달하면 더 내려가지 않는다
     * @param stepAmount      한 틱당 하락폭
     * @param stepIntervalMin 틱 간격(분)
     * @param startedAt       하락 기산 시각
     * @param stepIntervalSec 초 간격. null이면 기존 분 간격 사용
     */
    public record DutchParams(
            int startPrice, int floorPrice, int stepAmount, int stepIntervalMin, Instant startedAt, Integer stepIntervalSec) {
        public DutchParams(int startPrice, int floorPrice, int stepAmount, int stepIntervalMin, Instant startedAt) {
            this(startPrice, floorPrice, stepAmount, stepIntervalMin, startedAt, null);
        }

        public long intervalSeconds() {
            return stepIntervalSec != null ? stepIntervalSec : stepIntervalMin * 60L;
        }
    }
}
