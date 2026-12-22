package com.getit.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * {@code Authorization: Bearer <access-token>}을 읽어 SecurityContext를 채운다.
 *
 * <p>공개 읽기는 토큰 부재만 허용한다. 헤더가 있는데 유효하지 않으면 401이다.
 * 그 밖의 경로는 기존 인가 규칙이 처리한다. 특히 refresh/logout은 만료된 액세스 토큰과
 * 무관하게 본문의 리프레시 토큰으로 동작한다(account-api.md §2).
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String HEADER = "Authorization";
    private static final String PREFIX = "Bearer ";

    private final JwtTokenService tokenService;
    private final CurrentAdminReader admins;
    private final RequestMatcher publicReads;
    private final AuthenticationEntryPoint entryPoint;

    public JwtAuthenticationFilter(JwtTokenService tokenService, CurrentAdminReader admins,
            RequestMatcher publicReads, AuthenticationEntryPoint entryPoint) {
        this.tokenService = tokenService;
        this.admins = admins;
        this.publicReads = publicReads;
        this.entryPoint = entryPoint;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String token = bearerToken(request);
        AuthPrincipal principal = token == null ? null : tokenService.parseAccessToken(token);
        if (publicReads.matches(request) && request.getHeader(HEADER) != null
                && principal == null) {
            SecurityContextHolder.clearContext();
            entryPoint.commence(request, response, new BadCredentialsException("유효하지 않은 액세스 토큰입니다."));
            return;
        }
        if (principal != null && principal.isAdmin() && !admins.isAdmin(principal.userId())) {
            // 권한을 거둔 뒤다. 토큰은 여전히 유효하므로 일반 회원으로 대한다.
            principal = principal.withoutAdmin();
        }
        if (principal != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            var authentication = new UsernamePasswordAuthenticationToken(
                    principal,
                    null,
                    List.of(new SimpleGrantedAuthority(principal.role().authority())));
            SecurityContextHolder.getContext().setAuthentication(authentication);
        }
        filterChain.doFilter(request, response);
    }

    private static String bearerToken(HttpServletRequest request) {
        String header = request.getHeader(HEADER);
        if (header == null || !header.startsWith(PREFIX)) {
            return null;
        }
        String value = header.substring(PREFIX.length()).trim();
        return value.isEmpty() ? null : value;
    }
}
