package com.getit.common.security;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JWT 설정. 비밀키는 설정 파일에 넣지 않고 환경 변수로 주입한다.
 *
 * <p>키를 아는 사람은 아무 회원이나 관리자의 토큰을 만들 수 있다. 그래서 키가 없거나 저장소에 공개된
 * 값이면 서버가 뜨지 않는다.
 *
 * @param secret          HS256 서명 키. 최소 32바이트이고 예시 값이 아니어야 한다
 * @param issuer          토큰 발급자 식별자
 * @param accessTokenTtl  액세스 토큰 수명. 24시간이며 만료 전 개별 폐기 경로는 없다({@code ACC-AUTH-005})
 * @param refreshTokenTtl 리프레시 토큰 수명. 해시는 {@code user_session}에 저장한다(ERD §3.26)
 * @param clockSkew       만료 검사 허용 오차. Nimbus 기본값은 60초인데 액세스 토큰이 그만큼 더
 *                        사는 셈이라 5초로 줄인다. 0으로 두지 않는 이유는 배포 환경에서 노드 간
 *                        시계 차이로 정상 토큰이 튕기는 것을 막기 위해서다
 */
@ConfigurationProperties(prefix = "getit.jwt")
public record JwtProperties(
        String secret,
        String issuer,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        Duration clockSkew) {

    /** 예전 기본값과 예시 파일의 값에 모두 들어 있는 말. 32바이트를 넘어 길이로는 걸러지지 않는다. */
    private static final String PLACEHOLDER = "change-me";

    public JwtProperties {
        if (secret == null || secret.getBytes(java.nio.charset.StandardCharsets.UTF_8).length < 32
                || secret.contains(PLACEHOLDER)) {
            throw new IllegalStateException("JWT_SECRET이 비었거나 32바이트보다 짧거나 예시 값 그대로입니다. "
                    + "openssl rand -base64 48 로 만든 값을 넣어 주세요.");
        }
        if (issuer == null || issuer.isBlank()) {
            issuer = "getit";
        }
        if (accessTokenTtl == null) {
            accessTokenTtl = Duration.ofHours(24);
        }
        if (refreshTokenTtl == null) {
            refreshTokenTtl = Duration.ofDays(14);
        }
        if (clockSkew == null) {
            clockSkew = Duration.ofSeconds(5);
        }
    }
}
