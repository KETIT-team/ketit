package com.getit.common.security;

import java.time.Instant;

/**
 * 인증된 호출자. {@code Authentication.getPrincipal()}에 실린다.
 *
 * <p>소유 조건(ownership predicate) 검사는 각 서비스가 이 {@code userId}로 수행한다.
 * 불일치는 403 {@code FORBIDDEN}이며 존재를 은닉하는 404로 바꾸지 않는다(trade-api.md §1.1).
 *
 * @param userId {@code user.id}
 * @param role   토큰이 실어 온 역할
 */
public record AuthPrincipal(Long userId, Role role, Instant issuedAt) {

    /** 관리자 권한만 뺀 같은 호출자. */
    AuthPrincipal withoutAdmin() {
        return new AuthPrincipal(userId, Role.USER, issuedAt);
    }

    public boolean isAdmin() {
        return role == Role.ADMIN;
    }
}
