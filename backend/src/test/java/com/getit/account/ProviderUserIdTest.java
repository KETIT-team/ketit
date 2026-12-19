package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 제공자 회원 ID 생성 규칙.
 *
 * <p>왜 이메일을 그대로 쓰지 않는지가 요점이다. SSAFY 회원 ID는 교육용 API 전체에서 전역
 * 유일인데 조회는 우리 apiKey 범위만 본다 — {@code test@naver.com}은 다른 팀이 선점해
 * 생성 {@code E4002}("이미 존재")·조회 {@code E4003}("존재하지 않음")로 둘 다 막혔다.
 * {@code user.id}가 그 충돌을 끊는다.
 */
class ProviderUserIdTest {

    @Test
    void namespacesWithUserIdSoCommonAddressesCannotCollide() {
        // 같은 로컬파트라도 회원이 다르면 다른 ID다 — 이게 없으면 선점당한다.
        assertThat(LinkedAccountTransactions.providerUserId(14L, "test@naver.com"))
                .isEqualTo("test-14@getit.ssafy");
        assertThat(LinkedAccountTransactions.providerUserId(15L, "test@gmail.com"))
                .isEqualTo("test-15@getit.ssafy");
    }

    @Test
    void keepsOnlyCharactersTheProviderAccepts() {
        assertThat(LinkedAccountTransactions.providerUserId(7L, "김구매+tag@naver.com"))
                .isEqualTo("tag-7@getit.ssafy");
        // 로컬파트가 통째로 걸러져도 user.id만으로 유일하다.
        assertThat(LinkedAccountTransactions.providerUserId(7L, "김구매@naver.com"))
                .isEqualTo("u-7@getit.ssafy");
        assertThat(LinkedAccountTransactions.providerUserId(7L, "골뱅이없음"))
                .isEqualTo("u-7@getit.ssafy");
    }

    @Test
    void truncatesLongLocalPartsButKeepsTheUserIdSuffix() {
        String id = LinkedAccountTransactions.providerUserId(99L, "a".repeat(40) + "@naver.com");
        assertThat(id).isEqualTo("a".repeat(20) + "-99@getit.ssafy");
    }
}
