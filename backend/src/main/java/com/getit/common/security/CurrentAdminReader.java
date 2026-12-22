package com.getit.common.security;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 그 회원이 <b>지금도</b> 관리자인지 읽는다({@code ACC-AUTH-004}).
 *
 * <p>역할은 토큰에 적혀 있고 토큰은 만료까지 폐기할 수 없다({@code ACC-AUTH-005}). 토큰만 믿으면 권한을 거둔 뒤에도
 * 최대 24시간 동안 정산과 환불을 확정할 수 있다. 관리자 토큰일 때만 부르므로 일반 회원의 요청에는 조회가 늘지 않는다.
 */
@Component
public class CurrentAdminReader {

    private final JdbcClient jdbcClient;

    public CurrentAdminReader(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public boolean isAdmin(Long userId) {
        return jdbcClient.sql("SELECT COUNT(*) FROM `user` WHERE id = :id AND role = 'ADMIN'")
                .param("id", userId).query(Long.class).single() > 0;
    }
}
