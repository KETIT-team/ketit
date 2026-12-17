package com.getit.account;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.getit.common.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 시간과 주소별 상한. 요청으로 확인할 수 있는 계정별 상한은 {@link AuthApiTest}가 본다. */
class LoginAttemptLimitTest {

    private static final Instant NOW = Instant.parse("2026-12-17T00:00:00Z");
    private static final String ADDRESS = "198.51.100.1";

    private final LoginAttemptLimit limit = new LoginAttemptLimit();

    @Test
    @DisplayName("10분이 지난 시도는 세지 않는다 (ACC-AUTH-009)")
    void forgetsAfterWindow() {
        for (int i = 0; i < 10; i++) {
            limit.acquire(ADDRESS, "a@x", NOW);
        }
        assertBlocked("a@x", NOW.plus(Duration.ofMinutes(10)).minusMillis(1));

        assertAllowed("a@x", NOW.plus(Duration.ofMinutes(10)));
    }

    @Test
    @DisplayName("계정을 바꿔 가며 시도해도 한 주소에서 100번이면 막힌다 (ACC-AUTH-009)")
    void blocksSprayingAcrossAccounts() {
        for (int i = 0; i < 100; i++) {
            limit.acquire(ADDRESS, "user" + i, NOW);
        }

        assertBlocked("another", NOW);
        assertThatCode(() -> limit.acquire("198.51.100.2", "another", NOW)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("자기 계정으로 로그인해도 같은 주소의 다른 실패는 지워지지 않는다 (ACC-AUTH-009)")
    void ownSuccessDoesNotResetTheAddress() {
        for (int i = 0; i < 99; i++) {
            limit.acquire(ADDRESS, "user" + i, NOW);
        }
        limit.acquire(ADDRESS, "mine", NOW);
        limit.succeeded(ADDRESS, "mine", NOW);

        assertAllowed("another", NOW);
        assertBlocked("one-more", NOW);
    }

    private void assertAllowed(String account, Instant now) {
        assertThatCode(() -> limit.acquire(ADDRESS, account, now)).doesNotThrowAnyException();
    }

    private void assertBlocked(String account, Instant now) {
        assertThatThrownBy(() -> limit.acquire(ADDRESS, account, now))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> org.assertj.core.api.Assertions.assertThat(e.code()).isEqualTo("RATE_LIMITED"));
    }
}
