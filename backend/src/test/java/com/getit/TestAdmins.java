package com.getit;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 테스트 회원을 관리자로 만든다. 관리자 토큰만 발급해서는 관리자가 되지 않는다 — 서버가 DB의 역할을 다시 본다
 * ({@code ACC-AUTH-004}). 그 번호의 회원이 없으면 함께 만든다.
 */
public final class TestAdmins {

    private TestAdmins() {
    }

    public static void grant(JdbcClient jdbcClient, long userId) {
        jdbcClient.sql("""
                        INSERT INTO `user` (id, email, password_hash, nickname, role, created_at, updated_at)
                        VALUES (:id, CONCAT('admin-', :id, '@grant.test'), 'x', CONCAT('관리자', :id), 'ADMIN', NOW(6), NOW(6))
                        ON DUPLICATE KEY UPDATE role = 'ADMIN'
                        """)
                .param("id", userId).update();
    }
}
