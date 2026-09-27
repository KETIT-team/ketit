package com.getit.listing.dto;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 매물 표현. 정본은 listing-api.md §2.4와 상세 조회 응답 예시다.
 *
 * <p>{@code updated_at}은 어떤 응답에도 넣지 않는다(ERD §3.6 {@code 비노출}).
 *
 * <p>{@code reservedBuyerId}·{@code reservedUntil}은 서비스가 판매자와 예약 구매자에게만
 * 채우며, 다른 사용자와 비로그인 응답에서는 필드 자체를 생략한다.
 *
 * @param currentUnitPrice 응답 조립 시점의 계산값이다. 저장 컬럼이 아니다
 * @param discountRate     정수 퍼센트로 버림한 값. 저장 컬럼이 아니다
 * @param pricedAt         위 두 값의 기준 시각. 시간의 함수인 가격을 기준 시각 없이 주면
 *                         클라이언트가 캐시했을 때 언제 가격인지 알 수 없다
 * @param offerAvailable   가격제안을 낼 수 있는가({@code OFFER-OFFER-003})
 * @param minOfferedPrice  제안 최소 금액. {@code offerAvailable}이 거짓이면 {@code null}
 * @param remainingOfferCount 인증 사용자가 남긴 제안 가능 횟수. 비로그인·판매자 본인이면 {@code null}
 */
public record ListingResponse(
        Long listingId,
        Long sellerId,
        String sellerNickname,
        BigDecimal sellerReviewScore,
        Long performanceId,
        Long sessionId,
        OffsetDateTime sessionStartsAt,
        String type,
        int quantity,
        String seatType,
        String seatGrade,
        Integer floor,
        String zone,
        String rowNo,
        List<Integer> seatNumbers,
        List<Integer> entryNo,
        boolean sellerAttestedAdjacent,
        List<String> delivery,
        Integer price,
        int faceValue,
        int currentUnitPrice,
        int discountRate,
        boolean negotiable,
        Boolean offerAvailable,
        Integer minOfferedPrice,
        Integer remainingOfferCount,
        DutchResponse dutch,
        String description,
        String status,
        int version,
        OffsetDateTime createdAt,
        OffsetDateTime pricedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long reservedBuyerId,
        @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime reservedUntil) {

    /**
     * 응답에 실리는 더치 조건.
     *
     * @param nextDropAt    다음 하락 시각. 현재가가 이미 하한이면 {@code null}
     * @param nextUnitPrice 다음 하락 이후 단가. 같은 조건에서 {@code null}
     */
    public record DutchResponse(
            int startPrice,
            int floorPrice,
            int stepAmount,
            int stepIntervalMin,
            OffsetDateTime startedAt,
            OffsetDateTime nextDropAt,
            Integer nextUnitPrice,
            Integer stepIntervalSec) {
    }
}
