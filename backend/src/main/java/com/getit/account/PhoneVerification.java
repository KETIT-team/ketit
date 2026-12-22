package com.getit.account;

import com.getit.common.jpa.BaseCreatedAtEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * 휴대전화 인증 시도 1건. 스키마 정본은 docs/erd/getit-erd.md §3.20이다.
 *
 * <h2>코드 원문을 저장한다</h2>
 *
 * <p>MO 방식에서 증명하는 것은 "코드를 안다"가 아니라 <b>"그 번호에서 발신했다"</b>이다.
 * 코드는 화면에 그대로 표시되고 QR에 담기므로 비밀이 아니며, 제공자 조회 API에
 * {@code text}로 넘겨야 하므로 해시로는 아무것도 할 수 없다. 건마다 확인 횟수를 제한하는 것
 * ({@code PhoneVerificationService.MAX_CHECKS})도 추측을 막으려는 게 아니라 제공자 조회를 아끼려는 것이다.
 *
 * <p>{@code consumed_at}이 채워지는 경로는 넷이다 — 번호 교체 완료, 가입 완료, 비밀번호
 * 재설정 완료, 그리고 같은 번호·같은 목적으로 새 발급을 요청해 이전 건이 밀려나는 경우.
 */
@Entity
@Table(name = "phone_verification")
public class PhoneVerification extends BaseCreatedAtEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** {@code CHANGE}에서만 채운다. 가입과 비밀번호 찾기는 로그인 전이라 회원을 모른다. */
    @Column(name = "user_id")
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false, length = 20)
    private VerificationPurpose purpose;

    @Column(name = "phone_number", nullable = false, length = 20)
    private String phoneNumber;

    /** 사용자가 문자로 보낼 본문 전체. 접두사를 포함한다(예: {@code "GETIT 482913"}). */
    @Column(name = "code", nullable = false, length = 30)
    private String code;

    /** 발급 후 5분. */
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    /** 소유 확인이 성립한 시각. NULL이면 아직 문자가 도착하지 않았다. */
    @Column(name = "verified_at")
    private Instant verifiedAt;

    /** 제공자 조회 횟수. 호출 예산을 서버가 지킨다. */
    @Column(name = "check_count", nullable = false)
    private int checkCount;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    protected PhoneVerification() {
    }

    private PhoneVerification(
            Long userId, VerificationPurpose purpose, String phoneNumber, String code,
            Instant expiresAt) {
        this.userId = userId;
        this.purpose = purpose;
        this.phoneNumber = phoneNumber;
        this.code = code;
        this.expiresAt = expiresAt;
    }

    public static PhoneVerification issue(
            Long userId, VerificationPurpose purpose, String phoneNumber, String code,
            Instant expiresAt) {
        return new PhoneVerification(userId, purpose, phoneNumber, code, expiresAt);
    }

    /** 소유 확인 성립. 이미 성립한 건에 다시 부르면 처음 시각을 유지한다. */
    public void markVerified(Instant at) {
        if (verifiedAt == null) {
            verifiedAt = at;
        }
    }

    /** 소진한다. 네 경로가 모두 이 한 값을 쓴다. */
    public void consume(Instant at) {
        if (consumedAt == null) {
            consumedAt = at;
        }
    }

    /** 조회 1회를 센다. 증가한 뒤의 값을 돌려준다. */
    public int recordCheck() {
        return ++checkCount;
    }

    public boolean isVerified() {
        return verifiedAt != null;
    }

    public boolean isConsumed() {
        return consumedAt != null;
    }

    public boolean isExpired(Instant at) {
        return !expiresAt.isAfter(at);
    }

    public Long getId() {
        return id;
    }

    public Long getUserId() {
        return userId;
    }

    public VerificationPurpose getPurpose() {
        return purpose;
    }

    public String getPhoneNumber() {
        return phoneNumber;
    }

    public String getCode() {
        return code;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getVerifiedAt() {
        return verifiedAt;
    }

    public int getCheckCount() {
        return checkCount;
    }
}
