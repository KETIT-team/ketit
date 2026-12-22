package com.getit.common.security;

import com.getit.common.idempotency.IdempotencyInterceptor;
import java.time.Duration;
import java.util.List;
import java.util.Arrays;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.ObjectMapper;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * 인증·인가 구성. 정본은 docs/api/trade-api.md §1.1이다.
 *
 * <ul>
 *   <li>기본은 {@code Authorization: Bearer <access-token>}을 요구하는 것이다.</li>
 *   <li>예외는 아래 목록이 전부다 — 로그인 전에 부르는 경로({@code PUBLIC_POST}), 누구나 보는 공연·매물 조회
 *       ({@code PUBLIC_GET}), 웹소켓 접속, 상태 확인, API 문서.</li>
 *   <li>{@code /api/admin/**}는 {@code ADMIN}만 접근한다. {@code USER}의 호출은 403이다.</li>
 *   <li>세션을 만들지 않는다. 상태는 토큰에만 있다.</li>
 * </ul>
 */
@Configuration
@EnableConfigurationProperties({JwtProperties.class, CorsProperties.class})
public class SecurityConfig {
    private static final AntPathMatcher PUBLIC_PATH_MATCHER = new AntPathMatcher();

    /**
     * 토큰을 요구하지 않는 POST 경로. account-api.md §2·§3이 정본이다.
     *
     * <p>갱신과 로그아웃이 여기 있는 이유는 같다 — 둘 다 액세스 토큰이 이미 만료된 상태에서
     * 부르는 경로이고, 대상 세션은 본문의 리프레시 토큰이 특정한다(§2 refresh·logout).
     *
     * <p>휴대전화 인증 두 경로도 여기 있다. 가입과 비밀번호 찾기가 로그인 전에 인증을 받기
     * 때문이다. {@code purpose = CHANGE}일 때만 {@code PhoneVerificationService}가 토큰을
     * 요구한다 — 인가 판정이 경로가 아니라 목적에 달려 있어 필터로는 나눌 수 없다.
     */
    private static final String[] PUBLIC_POST = {
            "/api/auth/signup",
            "/api/auth/login",
            "/api/auth/refresh",
            "/api/auth/logout",
            // 로그인하지 못하는 사람이 부르는 경로다.
            "/api/auth/password-reset",
            "/api/phone-verifications",
            "/api/phone-verifications/*/check"
    };

    /**
     * 공개 읽기 경로. 토큰이 없어도 401이 아니고, 타인 것을 봐도 403이 아니다.
     *
     * <p>trade-api.md §1.1은 "모든 엔드포인트가 Bearer를 요구한다"고 적지만 그 진술의 범위는
     * 그 문서가 다루는 거래 엔드포인트다. 영역 문서들이 아래 예외를 명시적으로 선언한다.
     *
     * <ul>
     *   <li>account-api.md §1.3 — {@code GET /api/users/{userId}}, {@code .../reviews}
     *       ({@code ACC-AUTH-004}, {@code ACC-PROF-004})</li>
     *   <li>performance-catalog-api.md §2~§4 — 공연·좌석등급·회차 조회 전부</li>
     *   <li>listing-api.md §1 — {@code GET /api/listings/{listingId}}, 홈 더치 목록 {@code GET /api/home/dutch-listings},
     *       홈 최신 매물 목록 {@code GET /api/home/recent-listings}</li>
     *   <li>search-api.md §1.1 — 매물 검색과 필터 옵션. 챗봇({@code /api/search/chat})은 인증 필요</li>
     *   <li>account-api.md — VAPID 공개키({@code /api/push/vapid-public-key}). 구독 등록·해지는
     *       인증이 필요하다({@code ACC-PUSH-001})</li>
     * </ul>
     *
     * <p>토큰이 실려 오면 {@link JwtAuthenticationFilter}가 그대로 검증해 컨텍스트를 채운다.
     * 다만 응답 내용은 토큰 유무에 따라 달라지지 않는다(search-api.md §1.1).
     */
    private static final String[] PUBLIC_GET = {
            "/api/users/*/reviews",
            "/api/users/*",
            "/api/performances",
            "/api/performances/*",
            "/api/performances/*/seat-grades",
            "/api/performances/*/seat-options",
            "/api/performances/*/seat-zones",
            "/api/performances/*/sessions",
            "/api/performances/*/listings",
            // /api/performances/*는 한 세그먼트만 삼킨다. 두 세그먼트짜리는 따로 적는다.
            "/api/performances/lastcall/calendar",
            "/api/performances/popular/genres",
            "/api/listings/*",
            "/api/home/dutch-listings",
            "/api/home/recent-listings",
            "/api/search/listings",
            "/api/search/filter-options",
            "/api/push/vapid-public-key",
            "/api/user-images/*",
            "/api/poster-images"
    };

    /**
     * {@link #PUBLIC_GET}의 와일드카드에 걸리지만 실제로는 인증이 필요한 경로.
     *
     * <p>{@code /api/users/*}는 {@code /api/users/me}를, {@code /api/listings/*}는
     * {@code /api/listings/mine}을 함께 삼킨다. 규칙은 먼저 선언한 쪽이 이기므로
     * 이 목록을 공개 목록보다 <b>앞에</b> 둔다.
     */
    private static final String[] AUTHENTICATED_GET_BEFORE_PUBLIC = {
            "/api/users/me",
            "/api/users/*/violations",
            "/api/listings/mine",
            // /api/performances/*가 삼키는 본인 전용 목록(PERF-VIEW-004·PERF-WISH-002)
            "/api/performances/viewed",
            "/api/performances/wishes",
            "/api/performances/wished-ids"
    };

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            JwtTokenService tokenService,
            CurrentAdminReader admins,
            ObjectMapper objectMapper,
            CorsConfigurationSource corsConfigurationSource) throws Exception {

        return http
                // 토큰을 헤더로 싣고 세션·쿠키를 쓰지 않으므로 CSRF 대상이 없다.
                .csrf(csrf -> csrf.disable())
                // HSTS는 도메인 전체에 걸린다. 같은 도메인의 Jenkins가 http(8080)라 켜면 거기 들어갈 수 없다.
                // Jenkins를 https 뒤로 옮긴 다음 켠다(deploy/jenkins/README.md "남은 위험").
                .headers(headers -> headers.httpStrictTransportSecurity(hsts -> hsts.disable()))
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .logout(logout -> logout.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, PUBLIC_POST).permitAll()
                        // 브라우저 WebSocket은 STOMP CONNECT 프레임에서 Bearer를 검증한다.
                        .requestMatchers(HttpMethod.GET, "/ws-chat").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers(
                                "/v3/api-docs/**",
                                "/swagger-ui.html",
                                "/swagger-ui/**").permitAll()
                        // 관리자 경로를 먼저 잠근다. USER의 호출은 401이 아니라 403이다(§1.1).
                        .requestMatchers("/api/admin/**").hasRole(Role.ADMIN.name())
                        // 순서가 계약이다 — 공개 와일드카드에 삼켜지는 보호 경로를 먼저 선언한다.
                        .requestMatchers(HttpMethod.GET, AUTHENTICATED_GET_BEFORE_PUBLIC).authenticated()
                        .requestMatchers(HttpMethod.GET, PUBLIC_GET).permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(new RestAuthenticationEntryPoint(objectMapper))
                        .accessDeniedHandler(new RestAccessDeniedHandler(objectMapper)))
                .addFilterBefore(
                        new JwtAuthenticationFilter(tokenService, admins, request -> "GET".equals(request.getMethod())
                                && Arrays.stream(PUBLIC_GET).anyMatch(pattern -> PUBLIC_PATH_MATCHER.match(
                                        pattern, request.getRequestURI().substring(request.getContextPath().length()))),
                                new RestAuthenticationEntryPoint(objectMapper)),
                        UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    /**
     * 프론트엔드 오리진 허용. 오리진 목록은 {@link CorsProperties}가 설정에서 읽는다.
     *
     * <p>{@code allowCredentials}를 켜지 않는다 — 인증은 쿠키가 아니라 {@code Authorization}
     * 헤더로만 이뤄지므로(trade-api.md §1.1) 자격증명 동반 요청을 허용할 이유가 없다.
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(properties.allowedOrigins());
        configuration.setAllowedMethods(List.of("GET", "POST", "PATCH", "PUT", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of(
                HttpHeaders.AUTHORIZATION,
                HttpHeaders.CONTENT_TYPE,
                IdempotencyInterceptor.HEADER));
        // 생성 응답의 Location을 브라우저 JS가 읽을 수 있어야 한다.
        configuration.setExposedHeaders(List.of(HttpHeaders.LOCATION));
        configuration.setMaxAge(Duration.ofHours(1));

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", configuration);
        return source;
    }

    /**
     * 비밀번호 해시. {@code user.password_hash}는 솔트를 포함한 단방향 해시이며
     * 원문과 해시 모두 어떤 응답에도 나가지 않는다(ERD §3.1, {@code ACC-AUTH-002}).
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
