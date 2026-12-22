package com.getit.common.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;

/**
 * 액세스·리프레시 토큰의 발급과 해석. HS256 대칭키 서명이다.
 *
 * <p>이 클래스는 토큰 자체만 다룬다. 리프레시 토큰의 저장·폐기(= {@code user_session} 행)는
 * 계정 영역이 소유하며 ERD §3.26이 정본이다.
 */
@Service
public class JwtTokenService {

    /** 역할을 싣는 클레임 이름. */
    public static final String CLAIM_ROLE = "role";
    /** 토큰 종류를 싣는 클레임 이름. 액세스 토큰으로 리프레시를 시도하는 것을 막는다. */
    public static final String CLAIM_TOKEN_TYPE = "typ";

    public static final String TYPE_ACCESS = "access";
    public static final String TYPE_REFRESH = "refresh";

    private final JwtProperties properties;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;

    public JwtTokenService(JwtProperties properties) {
        this.properties = properties;
        SecretKeySpec key = new SecretKeySpec(
                properties.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));

        NimbusJwtDecoder nimbusDecoder = NimbusJwtDecoder.withSecretKey(key)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        // 만료 검사 허용 오차와 발급자 검증. 기본 60초 오차는 JwtProperties가 5초로 줄인다.
        nimbusDecoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(properties.clockSkew()),
                new JwtIssuerValidator(properties.issuer())));
        this.decoder = nimbusDecoder;
    }

    public String issueAccessToken(Long userId, Role role) {
        return issue(userId, role, TYPE_ACCESS, properties.accessTokenTtl());
    }

    public String issueRefreshToken(Long userId, Role role) {
        return issue(userId, role, TYPE_REFRESH, properties.refreshTokenTtl());
    }

    private String issue(Long userId, Role role, String tokenType, Duration ttl) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                // 토큰마다 다른 jti를 싣는다. 없으면 같은 초에 같은 사용자로 두 번 발급된 토큰이
                // 문자열까지 같아지고(iat·exp가 초 단위라서) 그 해시를 유일 키로 쓰는
                // user_session.refresh_token_hash가 충돌한다 — 두 기기 동시 로그인이나
                // 로그인 직후 갱신이 500으로 터진다(ACC-AUTH-006).
                .id(UUID.randomUUID().toString())
                .subject(String.valueOf(userId))
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
                .claim(CLAIM_ROLE, role.name())
                .claim(CLAIM_TOKEN_TYPE, tokenType)
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    /**
     * 액세스 토큰을 해석한다.
     *
     * @return 유효한 액세스 토큰이면 호출자, 서명·만료·종류가 어긋나면 {@code null}
     */
    public AuthPrincipal parseAccessToken(String token) {
        Jwt jwt;
        try {
            jwt = decoder.decode(token);
        } catch (JwtException e) {
            return null;
        }
        if (!TYPE_ACCESS.equals(jwt.getClaimAsString(CLAIM_TOKEN_TYPE))) {
            return null;
        }
        String roleName = jwt.getClaimAsString(CLAIM_ROLE);
        if (roleName == null) {
            return null;
        }
        try {
            return new AuthPrincipal(Long.valueOf(jwt.getSubject()), Role.valueOf(roleName), jwt.getIssuedAt());
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
    }

    /**
     * 리프레시 토큰을 해석한다. 해석에 성공해도 폐기 여부는 {@code user_session}을 확인해야 한다.
     *
     * @return 유효한 리프레시 토큰이면 호출자, 아니면 {@code null}
     */
    public AuthPrincipal parseRefreshToken(String token) {
        Jwt jwt;
        try {
            jwt = decoder.decode(token);
        } catch (JwtException e) {
            return null;
        }
        if (!TYPE_REFRESH.equals(jwt.getClaimAsString(CLAIM_TOKEN_TYPE))) {
            return null;
        }
        String roleName = jwt.getClaimAsString(CLAIM_ROLE);
        if (roleName == null) {
            return null;
        }
        try {
            return new AuthPrincipal(Long.valueOf(jwt.getSubject()), Role.valueOf(roleName), jwt.getIssuedAt());
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
    }
}
