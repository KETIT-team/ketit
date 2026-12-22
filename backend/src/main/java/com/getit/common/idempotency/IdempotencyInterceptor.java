package com.getit.common.idempotency;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.security.CurrentUserProvider;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * {@link Idempotent} 엔드포인트의 멱등 처리. 정본은 docs/api/trade-api.md §1.5다.
 *
 * <p>재생이 핸들러보다 앞에 있어야 하므로 {@code preHandle}에서 판정한다. 그 결과
 * <b>이미 성공한 요청의 재전송은 {@code VERSION_CONFLICT}나 상태 충돌이 아니라 원 응답을 받는다.</b>
 */
public class IdempotencyInterceptor implements HandlerInterceptor {

    public static final String HEADER = "Idempotency-Key";

    private static final int MAX_KEY_LENGTH = 200;
    private static final String RECORD_ID_ATTRIBUTE =
            IdempotencyInterceptor.class.getName() + ".recordId";

    private final IdempotencyService idempotencyService;
    private final CurrentUserProvider currentUserProvider;

    public IdempotencyInterceptor(
            IdempotencyService idempotencyService,
            CurrentUserProvider currentUserProvider) {
        this.idempotencyService = idempotencyService;
        this.currentUserProvider = currentUserProvider;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {

        Idempotent annotation = annotationOf(handler);
        if (annotation == null) {
            return true;
        }

        String key = request.getHeader(HEADER);
        if (key == null || key.isBlank()) {
            throw ApiException.of(ErrorCode.IDEMPOTENCY_KEY_REQUIRED);
        }
        if (key.length() > MAX_KEY_LENGTH) {
            throw ApiException.of(ErrorCode.MALFORMED_REQUEST, "요청 식별자는 최대 200자입니다.");
        }

        String routeTemplate = routeTemplate(request);
        IdempotencyScope scope = new IdempotencyScope(
                currentUserProvider.requireUserId(),
                request.getMethod().toUpperCase(java.util.Locale.ROOT),
                routeTemplate,
                resourceScopeKey(request, annotation, routeTemplate),
                key,
                annotation.operation(),
                annotation.resourceType());

        IdempotencyOutcome outcome = idempotencyService.begin(scope, fingerprint(request, routeTemplate));
        if (outcome instanceof IdempotencyOutcome.Replay replay) {
            writeReplay(response, replay);
            return false;
        }
        request.setAttribute(RECORD_ID_ATTRIBUTE, ((IdempotencyOutcome.Proceed) outcome).recordId());
        return true;
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request,
            HttpServletResponse response,
            Object handler,
            Exception ex) {

        String recordId = (String) request.getAttribute(RECORD_ID_ATTRIBUTE);
        if (recordId == null) {
            return;
        }

        if (rolledBackByContention(request)) {
            idempotencyService.abandon(recordId);
            return;
        }

        Object wrapper = request.getAttribute(IdempotencyCachingFilter.RESPONSE_WRAPPER_ATTRIBUTE);
        if (!(wrapper instanceof ContentCachingResponseWrapper cached)) {
            // 응답을 읽을 수 없으면 저장하지 않는다. 재요청이 핸들러를 다시 타는 편이 안전하다.
            idempotencyService.abandon(recordId);
            return;
        }

        int status = cached.getStatus();
        String body = new String(cached.getContentAsByteArray(), StandardCharsets.UTF_8);
        idempotencyService.complete(recordId, status, safeHeadersJson(cached), body.isBlank() ? null : body);
    }

    // ---- 내부 -----------------------------------------------------------

    /**
     * DB 교착·잠금 대기 초과로 끝난 요청인가. 응답은 409지만 요청이 틀린 것이 아니라 <b>처리되지 않은 것</b>이다.
     *
     * <p>저장하면 같은 키의 재시도가 계속 그 409만 받는다. 화면은 같은 내용을 같은 키로 다시 보내므로(client.ts
     * {@code commandKey}) 분쟁 판정이 메모를 고치기 전까지 풀리지 않았다. 5xx처럼 지우고 다시 처리한다.
     */
    private static boolean rolledBackByContention(HttpServletRequest request) {
        return request.getAttribute(DispatcherServlet.EXCEPTION_ATTRIBUTE) instanceof PessimisticLockingFailureException;
    }

    private static Idempotent annotationOf(Object handler) {
        if (handler instanceof HandlerMethod handlerMethod) {
            return handlerMethod.getMethodAnnotation(Idempotent.class);
        }
        return null;
    }

    /** 파라미터가 박힌 경로 원문이 아니라 정규 라우트 템플릿을 쓴다(ERD §3.19). */
    private static String routeTemplate(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern == null ? request.getRequestURI() : pattern.toString();
    }

    @SuppressWarnings("unchecked")
    private static String resourceScopeKey(
            HttpServletRequest request, Idempotent annotation, String routeTemplate) {

        String pathVariable = annotation.idPathVariable();
        if (pathVariable.isEmpty()) {
            return "CREATE:" + routeTemplate;
        }
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        Object id = variables instanceof Map<?, ?> map ? ((Map<String, String>) map).get(pathVariable) : null;
        if (id == null) {
            throw ApiException.of(ErrorCode.INTERNAL_ERROR);
        }
        return annotation.resourceType() + ":" + id;
    }

    /** 메서드·정규 경로·본문의 SHA-256(trade-api.md §1.5). */
    private static String fingerprint(HttpServletRequest request, String routeTemplate) {
        byte[] body = (byte[]) request.getAttribute(IdempotencyCachingFilter.REQUEST_BODY_ATTRIBUTE);
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw ApiException.of(ErrorCode.INTERNAL_ERROR);
        }
        digest.update(request.getMethod().getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 10);
        digest.update(routeTemplate.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 10);
        if (body != null) {
            digest.update(body);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** 사용자에게 안전한 헤더만 저장한다. 제공자 원문·내부 식별자는 넣지 않는다(§1.8). */
    private static String safeHeadersJson(ContentCachingResponseWrapper response) {
        String location = response.getHeader(HttpHeaders.LOCATION);
        if (location == null) {
            return null;
        }
        return "{\"Location\":\"" + location.replace("\"", "\\\"") + "\"}";
    }

    private static void writeReplay(HttpServletResponse response, IdempotencyOutcome.Replay replay)
            throws IOException {

        response.setStatus(replay.status());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        if (replay.headersJson() != null && replay.headersJson().contains("\"Location\"")) {
            String location = replay.headersJson()
                    .replaceAll(".*\"Location\"\\s*:\\s*\"", "")
                    .replaceAll("\".*", "");
            response.setHeader(HttpHeaders.LOCATION, location);
        }
        if (replay.bodyJson() != null) {
            response.getOutputStream().write(replay.bodyJson().getBytes(StandardCharsets.UTF_8));
        }
    }
}
