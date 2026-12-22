package com.getit.common.error;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;

/**
 * 도메인 예외. 오류코드를 들고 다니며 {@link GlobalExceptionHandler} 한 곳에서만 응답으로 변환된다.
 *
 * <p>컨트롤러·서비스에서 try-catch로 오류 응답을 직접 만들지 않는다
 * (docs/conventions/backend-spring-convention.md §7).
 *
 * <p>영역별 오류코드는 {@link ErrorCode}에 추가하지 않고 문자열로 싣는다 —
 * 예: {@code ApiException.of(HttpStatus.CONFLICT, "LISTING_NOT_AVAILABLE", "...")}.
 */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final List<FieldErrorItem> fieldErrors;
    private final Map<String, Object> details;

    private ApiException(HttpStatus status, String code, String message, List<FieldErrorItem> fieldErrors) {
        this(status, code, message, fieldErrors, Map.of());
    }

    private ApiException(HttpStatus status, String code, String message,
            List<FieldErrorItem> fieldErrors, Map<String, Object> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.fieldErrors = List.copyOf(fieldErrors);
        this.details = details;
    }

    public static ApiException of(ErrorCode errorCode) {
        return new ApiException(errorCode.status(), errorCode.name(), errorCode.defaultMessage(), List.of());
    }

    public static ApiException of(ErrorCode errorCode, String message) {
        return new ApiException(errorCode.status(), errorCode.name(), message, List.of());
    }

    /** 영역별 도메인 오류코드용. */
    public static ApiException of(HttpStatus status, String code, String message) {
        return new ApiException(status, code, message, List.of());
    }

    /** 코드만으로는 다음 행동을 정할 수 없어 명세가 추가 필드를 정해 둔 오류용. 값은 {@code null}일 수 있다. */
    public static ApiException of(HttpStatus status, String code, String message, Map<String, Object> details) {
        return new ApiException(status, code, message, List.of(), details);
    }

    /** 422 값 검증 실패. fieldErrors를 채운다. */
    public static ApiException validation(List<FieldErrorItem> fieldErrors) {
        return new ApiException(
                ErrorCode.VALIDATION_FAILED.status(),
                ErrorCode.VALIDATION_FAILED.name(),
                ErrorCode.VALIDATION_FAILED.defaultMessage(),
                fieldErrors);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public List<FieldErrorItem> fieldErrors() {
        return fieldErrors;
    }

    public ErrorResponse toResponse() {
        return new ErrorResponse(code, getMessage(), fieldErrors, details);
    }
}
