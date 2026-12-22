package com.getit.contract;

import com.getit.common.error.ApiException;
import com.getit.common.time.Kst;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * 판매 정지로 막힌 요청의 409 본문({@code ACC-SANCT-003}, account-api.md §1.5).
 *
 * <p>등록과 재활성이 서로 다른 영역에 있어서 한곳에서 만든다. 따로 만들면 한쪽만 종료 시각을 빠뜨린다.
 */
public final class SellerSuspensions {

    private SellerSuspensions() {
    }

    /** @param until 영구 정지면 {@code null}. 필드를 빼지 않고 {@code null}로 싣는다 */
    public static ApiException rejected(String sellerStatus, Instant until) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("sellerStatus", sellerStatus);
        details.put("sellSuspendedUntil", Kst.format(until));
        return ApiException.of(HttpStatus.CONFLICT, "SELLER_SUSPENDED",
                "판매 정지 상태에서는 이 작업을 할 수 없습니다.", details);
    }
}
