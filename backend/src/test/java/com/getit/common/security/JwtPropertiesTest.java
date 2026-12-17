package com.getit.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.FileSystemResource;

/** 저장소에 공개된 값으로 서명하면 누구나 관리자 토큰을 만들 수 있다. 그런 값으로는 서버가 뜨지 않아야 한다. */
class JwtPropertiesTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "short",
            // 예전 기본값과 예시 파일에 적혀 있던 값. 전부 32바이트를 넘어 길이 검사로는 걸리지 않는다.
            "getit-local-development-secret-key-change-me",
            "change-me-at-least-32-bytes-long-please"})
    @DisplayName("비었거나 짧거나 저장소에 공개된 서명 키는 거절하고 만드는 방법을 알려 준다")
    void rejectsUnsafeSecret(String secret) {
        assertThatThrownBy(() -> new JwtProperties(secret, "getit", null, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET")
                .hasMessageContaining("openssl rand -base64 48");
    }

    @Test
    @DisplayName("application.yml에 서명 키 기본값이 없다")
    void hasNoDefaultSecret() throws Exception {
        var yaml = new YamlPropertySourceLoader()
                .load("main", new FileSystemResource("src/main/resources/application.yml")).getFirst();

        assertThat(yaml.getProperty("getit.jwt.secret")).hasToString("${JWT_SECRET:}");
    }
}
