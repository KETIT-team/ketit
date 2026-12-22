package com.getit.common.security;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * 현재 요청의 호출자를 서비스 계층에 공급한다.
 *
 * <p>컨트롤러가 {@code userId}를 파라미터로 넘겨받는 대신 이 빈을 생성자 주입으로 받는다
 * (docs/conventions/backend-spring-convention.md §1).
 */
@Component
public class CurrentUserProvider {

    /** 인증된 호출자. 없으면 401. */
    public AuthPrincipal require() {
        AuthPrincipal principal = findPrincipal();
        if (principal == null) {
            throw ApiException.of(ErrorCode.UNAUTHENTICATED);
        }
        return principal;
    }

    public Long requireUserId() {
        return require().userId();
    }

    /** 인증 여부가 선택적인 경로용. 미인증이면 {@code null}. */
    public AuthPrincipal findPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return null;
        }
        return authentication.getPrincipal() instanceof AuthPrincipal principal ? principal : null;
    }

    /**
     * 소유 조건 검사. 호출자가 소유자가 아니면 403이다 — 존재를 은닉하는 404로 바꾸지 않는다
     * (escrow-order-requirements.md §1.2 (c)).
     *
     * <p><b>관리자도 예외가 아니다.</b> {@code ADMIN}이 닿는 곳은 분쟁 판정과 금융 대사 엔드포인트뿐이다
     * (rest-api-convention.md "권한"). 예전에는 여기서 관리자를 통과시켜, 이걸 쓰는 쓰기 경로 다섯 곳 —
     * 매물 수정·숨김·삭제, 자동구매에 쓸 결제수단, 연결 계좌 인증, 푸시 구독 해지 — 에서 관리자가 남의
     * 것을 바꿀 수 있었다. 남의 카드로 관리자 자신의 자동구매를 걸 수도 있었다. 관리자가 남의 것을
     * 읽어야 하는 조회는 이 메서드를 쓰지 않고 자기 규칙을 둔다(주문·결제 상세).
     */
    public void requireOwner(Long ownerUserId) {
        AuthPrincipal principal = require();
        if (!principal.userId().equals(ownerUserId)) {
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
    }
}
