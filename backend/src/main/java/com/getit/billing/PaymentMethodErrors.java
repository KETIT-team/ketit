package com.getit.billing;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.error.FieldErrorItem;
import java.util.List;
import org.springframework.http.HttpStatus;

/**
 * 결제수단 영역의 도메인 오류. 정본은 docs/api/trade-api.md §2다.
 */
public final class PaymentMethodErrors {

    private PaymentMethodErrors() {
    }

    /** 어느 사용자에게도 없는 결제수단. 타인 소유는 404가 아니라 403이다(§1.11). */
    public static ApiException notFound() {
        return ApiException.of(HttpStatus.NOT_FOUND, "PAYMENT_METHOD_NOT_FOUND",
                "결제수단을 찾을 수 없습니다.");
    }

    /** 이미 해지됐다. {@code REVOKED}에서 나가는 전이가 없다(ERD §5.7). */
    public static ApiException revoked() {
        return ApiException.of(HttpStatus.CONFLICT, "PAYMENT_METHOD_REVOKED",
                "이미 해지된 결제수단입니다.");
    }

    /** 해지가 미뤄진 상태다. 그 사이 수정·재해지를 받지 않는다. */
    public static ApiException revocationPending() {
        return ApiException.of(HttpStatus.CONFLICT, "PAYMENT_METHOD_REVOCATION_PENDING",
                "해지 처리 중인 결제수단입니다.");
    }

    /**
     * 팔고 있는 매물이나 끝나지 않은 판매 주문이 있는 판매자의 마지막 카드다({@code ESCROW-PT-001}).
     *
     * <p>막다른 길이 아니다. 카드 교체(PATCH)는 그대로 되고, 다른 카드를 먼저 등록해도 된다.
     */
    public static ApiException requiredForSale() {
        return ApiException.of(HttpStatus.CONFLICT, "PAYMENT_METHOD_REQUIRED_FOR_SALE",
                "판매 중인 티켓이나 끝나지 않은 판매가 있어 마지막 카드는 삭제할 수 없습니다. 다른 카드로 바꿔 주세요.");
    }

    /**
     * 같은 결제수단에 {@code REQUESTED}·{@code UNKNOWN} 결제가 있다.
     *
     * <p>카드 교체가 직렬화 불변식을 깨뜨리지 못하게 막는 규칙이다({@code AP-PAY-002}).
     */
    public static ApiException paymentInProgress() {
        return ApiException.of(HttpStatus.CONFLICT, "PAYMENT_IN_PROGRESS",
                "진행 중인 결제가 끝난 뒤에 다시 시도해 주세요.");
    }

    /** 카드번호 형식 위반. 값은 오류 메시지에도 싣지 않는다. */
    public static ApiException cardNumberInvalid() {
        return ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "CARD_NUMBER_INVALID",
                "카드 번호를 확인해 주세요.");
    }

    /**
     * 유효기간이 이미 지났다. 제공자에 묻지 않고 우리가 판정한다.
     *
     * <p>지난 카드는 제공자도 거절하지만 그 결과는 {@code CARD_NOT_REGISTRABLE} 하나로 뭉뚱그려져
     * 사용자가 어느 칸을 고쳐야 하는지 모른다. 날짜 비교는 우리가 확실히 할 수 있는 판정이다.
     */
    public static ApiException cardExpired() {
        return ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "CARD_EXPIRED",
                "유효기간이 지난 카드입니다.");
    }

    /**
     * 제공자의 명확한 거절(카드 없음·소유자 불일치·비정상·만료).
     *
     * <p><b>제공자 코드를 노출하지 않는다</b>(§1.8). 사용자가 할 수 있는 일이 "카드 정보 확인"
     * 하나뿐이라 코드를 보여줄 이유가 없고, 제공자 내부 코드는 우리 계약이 아니다.
     */
    public static ApiException cardNotRegistrable() {
        return ApiException.of(HttpStatus.UNPROCESSABLE_CONTENT, "CARD_NOT_REGISTRABLE",
                "카드 정보를 확인해 주세요.");
    }

    /** 바꿀 내용이 하나도 없는 PATCH. */
    public static ApiException nothingToUpdate() {
        return ApiException.validation(List.of(new FieldErrorItem(
                "alias", "NOTHING_TO_UPDATE", "별칭 또는 카드 교체 필드가 필요합니다.")));
    }

    /** 카드 교체 필드가 일부만 왔다. 다섯 개는 함께 온다. */
    public static ApiException incompleteCard() {
        return ApiException.validation(List.of(new FieldErrorItem(
                "cardNumber", "INCOMPLETE_CARD", "카드 교체에는 다섯 필드가 모두 필요합니다.")));
    }

    public static ApiException providerUnavailable() {
        return ApiException.of(ErrorCode.PROVIDER_UNAVAILABLE);
    }

    public static ApiException providerResultUnknown() {
        return ApiException.of(ErrorCode.PROVIDER_RESULT_UNKNOWN);
    }
}
