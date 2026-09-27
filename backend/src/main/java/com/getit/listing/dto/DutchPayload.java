package com.getit.listing.dto;

import java.time.OffsetDateTime;

/**
 * 요청에 실리는 더치옥션 조건. 가격·하락폭·시작시각과 분 또는 초 간격이 필수다.
 * (listing-api.md §2.2, {@code LIST-REG-006}).
 *
 * <p>전부 래퍼 타입인 이유는 "누락"과 "0"을 구분해야 하기 때문이다. {@code int}로 받으면
 * 생략한 {@code stepAmount}가 0으로 들어와 {@code DUTCH_PARAMS_INVALID}가 되는데, 실제로는
 * 필수 필드 누락이다.
 */
public record DutchPayload(
        Integer startPrice,
        Integer floorPrice,
        Integer stepAmount,
        Integer stepIntervalMin,
        OffsetDateTime startedAt,
        Integer stepIntervalSec) {
        public DutchPayload(Integer startPrice, Integer floorPrice, Integer stepAmount, Integer stepIntervalMin, OffsetDateTime startedAt) {
            this(startPrice, floorPrice, stepAmount, stepIntervalMin, startedAt, null);
        }
}
