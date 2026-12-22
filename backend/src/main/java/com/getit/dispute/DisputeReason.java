package com.getit.dispute;

/**
 * 분쟁 사유. ERD §3.2의 고정 값 여섯이며 자유 입력이 아니다.
 *
 * <p>고정한 이유는 판정 기준이 사유마다 다르기 때문이다. 특히 {@link #FALSE_ADJACENCY}만
 * 접수 시점에 추가 검증을 받고, 그 사유로 {@code BUYER_WON}이 나올 때만 판매자 제재가
 * 걸린다({@code AP-ORDER-006}).
 *
 * <p>환불 승인이 판매자에게 남기는 결과는 사유마다 셋 중 하나다 — 판매 정지({@link #isSanctionable}),
 * 판매자 취소와 같은 페널티({@link #isPenalized}), 아무것도 없음({@link #OTHER}).
 */
public enum DisputeReason {

    TICKET_NOT_DELIVERED,

    TICKET_INFO_MISMATCH,

    /** 허위 연석. 지정석 2매 이상이고 판매자가 연석을 표기한 매물에서만 성립한다. */
    FALSE_ADJACENCY,

    UNUSABLE_OR_DUPLICATE_TICKET,

    FALSE_FACE_VALUE,

    OTHER;

    public boolean isSanctionable() {
        return this == FALSE_ADJACENCY;
    }

    /**
     * 환불 승인 시 판매자 취소와 같은 페널티를 청구하는 사유({@code ESCROW-PT-004}).
     *
     * <p>판매자가 티켓을 보내지 않았거나 안내와 다른·쓸 수 없는 티켓을 보낸 경우다. 페널티가 없으면
     * 보내지 않고 분쟁에서 지는 쪽이 직접 취소(10%)보다 싸다. {@link #FALSE_ADJACENCY}는 판매 정지로
     * 처벌하므로 페널티를 얹지 않고, {@link #OTHER}는 귀책을 특정하지 못하므로 청구하지 않는다.
     */
    public boolean isPenalized() {
        return switch (this) {
            case TICKET_NOT_DELIVERED, TICKET_INFO_MISMATCH, UNUSABLE_OR_DUPLICATE_TICKET, FALSE_FACE_VALUE -> true;
            case FALSE_ADJACENCY, OTHER -> false;
        };
    }
}
