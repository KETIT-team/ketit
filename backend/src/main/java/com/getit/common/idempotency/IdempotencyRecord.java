package com.getit.common.idempotency;

import com.getit.common.jpa.BaseCreatedAtEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * HTTP 멱등 레코드. 스키마 정본은 docs/erd/getit-erd.md §3.19다.
 *
 * <p>기본키가 {@code VARCHAR} 계열인 유일한 엔터티다. {@code payment.idempotency_key}가 이 값을
 * <b>논리적으로만</b> 참조하며 FK 제약은 없다 — 보관 기간이 지난 행을 지울 때
 * {@code payment}가 정리를 막지 않아야 하기 때문이다(§4.4).
 *
 * <p>{@code key}는 MySQL 예약어이므로 백틱으로 감싼다.
 */
@Entity
@Table(name = "idempotency_record")
public class IdempotencyRecord extends BaseCreatedAtEntity {

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "owner_user_id", nullable = false)
    private Long ownerUserId;

    @Column(name = "operation", nullable = false, length = 60)
    private String operation;

    @Column(name = "resource_type", nullable = false, length = 40)
    private String resourceType;

    /** 확정된 리소스 PK. 생성 결과가 나오기 전에는 NULL이다. */
    @Column(name = "resource_id")
    private Long resourceId;

    /** 항상 non-null. 기존 리소스는 {@code <TYPE>:<id>}, 생성 명령은 {@code CREATE:<route>}. */
    @Column(name = "resource_scope_key", nullable = false, length = 120)
    private String resourceScopeKey;

    @Column(name = "method", nullable = false, length = 10)
    private String method;

    /** 정규 라우트 템플릿. 파라미터가 박힌 경로 원문을 저장하지 않는다. */
    @Column(name = "route_template", nullable = false, length = 200)
    private String routeTemplate;

    @Column(name = "`key`", nullable = false, length = 200)
    private String key;

    /** 메서드·경로·본문의 SHA-256. */
    @Column(name = "request_fingerprint", nullable = false, length = 64)
    private String requestFingerprint;

    /** 저장된 원 응답 상태코드. 처리 중이면 NULL이다. */
    @Column(name = "response_status")
    private Integer responseStatus;

    @Column(name = "response_headers", columnDefinition = "json")
    private String responseHeaders;

    @Column(name = "response_body", columnDefinition = "json")
    private String responseBody;

    protected IdempotencyRecord() {
    }

    private IdempotencyRecord(
            String id,
            Long ownerUserId,
            String operation,
            String resourceType,
            String resourceScopeKey,
            String method,
            String routeTemplate,
            String key,
            String requestFingerprint) {
        this.id = id;
        this.ownerUserId = ownerUserId;
        this.operation = operation;
        this.resourceType = resourceType;
        this.resourceScopeKey = resourceScopeKey;
        this.method = method;
        this.routeTemplate = routeTemplate;
        this.key = key;
        this.requestFingerprint = requestFingerprint;
    }

    /**
     * 처리 시작 표시. {@code response_status}가 NULL인 채로 커밋된다.
     * {@code created_at}은 저장할 때 기록한다.
     */
    static IdempotencyRecord start(
            String id,
            Long ownerUserId,
            String operation,
            String resourceType,
            String resourceScopeKey,
            String method,
            String routeTemplate,
            String key,
            String requestFingerprint) {
        return new IdempotencyRecord(
                id, ownerUserId, operation, resourceType, resourceScopeKey,
                method, routeTemplate, key, requestFingerprint);
    }

    /** 원 응답을 저장한다. 2xx와 4xx만 여기 도달한다(trade-api.md §1.5). */
    void completeWith(int status, String headersJson, String bodyJson) {
        this.responseStatus = status;
        this.responseHeaders = headersJson;
        this.responseBody = bodyJson;
    }

    void assignResource(Long resourceId) {
        this.resourceId = resourceId;
    }

    public boolean isInProgress() {
        return responseStatus == null;
    }

    public String getId() {
        return id;
    }

    public Long getOwnerUserId() {
        return ownerUserId;
    }

    public String getOperation() {
        return operation;
    }

    public String getResourceType() {
        return resourceType;
    }

    public Long getResourceId() {
        return resourceId;
    }

    public String getResourceScopeKey() {
        return resourceScopeKey;
    }

    public String getMethod() {
        return method;
    }

    public String getRouteTemplate() {
        return routeTemplate;
    }

    public String getKey() {
        return key;
    }

    public String getRequestFingerprint() {
        return requestFingerprint;
    }

    public Integer getResponseStatus() {
        return responseStatus;
    }

    public String getResponseHeaders() {
        return responseHeaders;
    }

    public String getResponseBody() {
        return responseBody;
    }
}
