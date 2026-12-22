package com.getit.notify;

import com.getit.common.error.ErrorCode;
import com.getit.common.security.AuthPrincipal;
import com.getit.common.time.Utc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import com.getit.contract.PushDeviceRegistry;
import com.getit.common.error.ApiException;
import com.getit.common.error.FieldErrorItem;
import com.getit.common.security.CurrentUserProvider;
import com.getit.notify.dto.PushSubscriptionRequest;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 구독 등록·해지. 정본은 {@code ACC-PUSH-001}과 docs/api/account-api.md다.
 *
 * <p><b>등록은 멱등이다.</b> 브라우저는 재구독 시 같은 {@code endpoint}를 준다. 멱등이 아니면
 * 같은 기기의 행이 쌓여 알림이 여러 번 간다.
 *
 * <p>{@code endpoint}는 서버가 나중에 직접 요청을 보내는 주소다. 브라우저 푸시 서비스가 아니면
 * 받지 않는다({@link PushEndpoints}).
 */
@Service
public class PushSubscriptionService implements PushDeviceRegistry {

    private static final Logger log = LoggerFactory.getLogger(PushSubscriptionService.class);

    /** base64url 문자만. 브라우저가 주는 키 형식이다. */
    private static final Pattern BASE64URL = Pattern.compile("^[A-Za-z0-9_-]+=*$");

    private final PushSubscriptionRepository subscriptions;
    private final CurrentUserProvider currentUserProvider;
    private final JdbcClient jdbcClient;

    public PushSubscriptionService(PushSubscriptionRepository subscriptions,
            CurrentUserProvider currentUserProvider, JdbcClient jdbcClient) {
        this.subscriptions = subscriptions;
        this.currentUserProvider = currentUserProvider;
        this.jdbcClient = jdbcClient;
    }

    // 읽고 나서 쓰는 방식이라 진짜 upsert는 아니다. 같은 기기가 첫 등록을 동시에 두 번 보내면 늦은 쪽은
    // 유니크 제약에 걸려 409를 받는다. 행은 하나만 남고 화면이 다음에 다시 등록하므로 그대로 둔다.
    @Transactional
    public void register(PushSubscriptionRequest request) {
        validate(request);
        AuthPrincipal principal = currentUserProvider.require();
        Long userId = principal.userId();
        requireIssuedAfterPasswordReset(principal);
        var sameEndpoint = subscriptions.findByEndpoint(request.endpoint());
        var sameInstallation = subscriptions.findByUserIdAndInstallationId(
                userId, request.installationId());

        if (sameEndpoint.isPresent()) {
            PushSubscription target = sameEndpoint.get();
            sameInstallation.filter(existing -> !existing.getId().equals(target.getId()))
                    .ifPresent(existing -> {
                        subscriptions.delete(existing);
                        // Hibernate는 한 번에 내보낼 때 UPDATE를 DELETE보다 먼저 보낸다. 지우기 전에 소유자를
                        // 바꾸면 (user_id, installation_id) 유니크에 걸리므로 삭제를 먼저 내보낸다.
                        subscriptions.flush();
                    });
            target.reassign(userId, request.installationId(), request.p256dh(), request.auth());
            return;
        }
        if (sameInstallation.isPresent()) {
            sameInstallation.get().replaceEndpoint(
                    request.endpoint(), request.p256dh(), request.auth());
            return;
        }
        subscriptions.save(PushSubscription.create(userId, request.endpoint(), request.p256dh(),
                request.auth(), request.installationId()));
    }

    /**
     * 비밀번호를 재설정하기 전에 받은 토큰이면 401이다({@code ACC-AUTH-008}).
     *
     * <p>액세스 토큰은 만료까지 폐기할 수 없지만({@code ACC-AUTH-005}) 구독은 토큰이 만료된 뒤에도 알림을 보낸다. 여기서
     * 막지 않으면 재설정이 지운 구독을 빼앗긴 토큰으로 되살릴 수 있다. 회원 행을 공유 잠금으로 읽어, 재설정과 겹치면
     * 그 커밋을 기다리거나 재설정이 방금 등록한 구독까지 지우게 한다. 토큰의 발급 시각은 초 단위라 재설정과 같은 초는
     * 거절한다.
     */
    private void requireIssuedAfterPasswordReset(AuthPrincipal principal) {
        boolean valid = jdbcClient.sql("""
                        SELECT password_changed_at IS NULL OR password_changed_at < :issuedAt
                        FROM `user` WHERE id = :id FOR SHARE
                        """)
                .param("issuedAt", Utc.toDb(principal.issuedAt())).param("id", principal.userId())
                .query(Boolean.class).optional().orElse(false);
        if (!valid) {
            throw ApiException.of(ErrorCode.UNAUTHENTICATED);
        }
    }

    /**
     * 해지. 없는 구독은 이미 해지된 것과 구별할 이유가 없어 조용히 끝낸다.
     *
     * <p>남의 구독이면 403이다. 존재를 숨기는 404로 바꾸지 않는다
     * ({@code escrow-order-requirements.md} §1.2(c)).
     */
    @Transactional
    public void unregister(String endpoint) {
        subscriptions.findByEndpoint(endpoint).ifPresent(subscription -> {
            // 소유 검사와 403 던지기를 여기서 다시 쓰지 않는다. requireOwner가 그 규칙을 갖고 있다
            // (관리자도 본인 구독만, account-api.md의 액터 "USER·ADMIN(본인 자신)").
            currentUserProvider.requireOwner(subscription.getUserId());
            subscriptions.delete(subscription);
        });
    }

    private static void validate(PushSubscriptionRequest request) {
        List<FieldErrorItem> errors = new ArrayList<>();
        if (request.endpoint() == null || !isAbsoluteHttpsUri(request.endpoint())) {
            errors.add(new FieldErrorItem("endpoint", "NOT_A_URL",
                    "endpoint는 https URL이어야 합니다."));
        } else if (request.endpoint().length() > 512) {
            errors.add(new FieldErrorItem("endpoint", "TOO_LONG",
                    "endpoint는 512자를 넘을 수 없습니다."));
        } else if (!PushEndpoints.isAllowed(request.endpoint())) {
            // 새 브라우저가 다른 푸시 서비스를 쓰기 시작하면 이 로그로 안다. 주소 전체는 그 기기로
            // 알림을 보낼 수 있는 값이라 호스트만 남긴다.
            log.warn("허용하지 않는 푸시 서비스라 등록을 거절했다. host={}",
                    URI.create(request.endpoint()).getHost());
            errors.add(new FieldErrorItem("endpoint", "UNSUPPORTED_PUSH_SERVICE",
                    "지원하지 않는 푸시 서비스 주소입니다."));
        }
        if (request.p256dh() == null || !BASE64URL.matcher(request.p256dh()).matches()) {
            errors.add(new FieldErrorItem("p256dh", "NOT_BASE64URL",
                    "p256dh는 base64url 문자열이어야 합니다."));
        } else if (request.p256dh().length() > 255) {
            errors.add(new FieldErrorItem("p256dh", "TOO_LONG",
                    "p256dh는 255자를 넘을 수 없습니다."));
        }
        if (request.auth() == null || !BASE64URL.matcher(request.auth()).matches()) {
            errors.add(new FieldErrorItem("auth", "NOT_BASE64URL",
                    "auth는 base64url 문자열이어야 합니다."));
        } else if (request.auth().length() > 64) {
            errors.add(new FieldErrorItem("auth", "TOO_LONG",
                    "auth는 64자를 넘을 수 없습니다."));
        }
        if (request.installationId() == null
                || !request.installationId().matches("^[A-Za-z0-9_-]{16,64}$")) {
            errors.add(new FieldErrorItem("installationId", "INVALID_FORMAT",
                    "installationId는 16~64자의 영문·숫자·하이픈 문자열이어야 합니다."));
        }
        if (!errors.isEmpty()) {
            throw ApiException.validation(errors);
        }
    }

    private static boolean isAbsoluteHttpsUri(String value) {
        try {
            URI uri = URI.create(value);
            return "https".equals(uri.getScheme()) && uri.getHost() != null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** {@inheritDoc} 비밀번호 재설정 트랜잭션에 얹혀 같이 커밋·롤백된다. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int forgetAll(Long userId) {
        return subscriptions.deleteAllByUserId(userId);
    }
}
