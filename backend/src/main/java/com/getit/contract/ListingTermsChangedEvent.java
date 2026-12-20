package com.getit.contract;

/**
 * 판매자가 {@code AVAILABLE} 매물의 판매 조건(가격·거래방식·가격제안 허용·정가)을 고쳤다.
 *
 * <p>가격제안 패키지가 받아 지금 조건으로 받을 수 없게 된 {@code PENDING} 제안을 같은 트랜잭션에서
 * 거절한다({@code OFFER-OFFER-015}). 발행 스레드에서 동기로 실행되므로 수정 트랜잭션에 합류한다.
 */
public record ListingTermsChangedEvent(Long listingId) { }
