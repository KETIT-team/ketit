package com.getit.refund;

/**
 * 환불 사유. ERD §3.2의 고정 값이며 확장하지 않는다.
 *
 * <p>셋 다 <b>토스페이먼츠 카드 취소</b> 하나로 처리된다. 환불이 계좌 이체로 등장하는 문서는
 * 결함이다 — 판매자에게 나가는 정산만 계좌 이체다({@code AP-PAY-011}).
 */
public enum RefundCause {

    /** 판매자가 티켓 전송 전에 취소했다. 페널티가 따라붙는다({@code ESCROW-PT-001}). */
    SELLER_CANCEL,

    /** 분쟁에서 환불이 승인됐다. 판매자 귀책 사유일 때만 페널티가 따라붙는다({@code ESCROW-PT-004}). */
    DISPUTE_BUYER_WON,

    /** 승인은 성공했는데 로컬 확정이 끝내 실패해 상쇄한다. 주문이 없어 {@code order_id}가 NULL이다. */
    APPROVAL_COMPENSATION
}
