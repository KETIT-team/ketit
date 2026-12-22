package com.getit.account;

import com.getit.common.jpa.BaseTimeEntity;
import com.getit.common.security.Role;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import org.hibernate.annotations.DynamicUpdate;

/**
 * 회원. 스키마 정본은 docs/erd/getit-erd.md §3.1이다.
 *
 * <p>가입은 이메일·비밀번호·닉네임과 소유 확인을 마친 휴대전화 인증 건을 받고
 * {@code seller_status = ACTIVE}, {@code review_score = NULL}로 시작하며 {@code phone_number}·
 * {@code phone_verified_at}은 그 인증 건의 번호로 채워진다({@code ACC-AUTH-001},
 * {@code ACC-PROF-001}). 계좌 연결·결제수단 등록은 가입 시점에 요구하지 않는다.
 *
 * <p>{@code password_hash}는 솔트를 포함한 단방향 해시이며 원문도 해시도 어떤 응답·로그에도
 * 나가지 않는다({@code ACC-AUTH-002}). 그래서 그 게터만 package-private이다.
 *
 * <p>{@code version}은 닉네임 변경이 사용자 변경 경로이기 때문에 있다({@code ACC-PROF-002}).
 * 제재 판정과 정지 만료 스케줄러는 이 토큰을 요구하지도 증가시키지도 않는다.
 *
 * <p>{@code ssafy_user_key}는 최초 계좌 연결 때 채운다. 가입할 때는 비어 있다.
 *
 * <p><b>바뀐 컬럼만 쓴다({@code @DynamicUpdate}).</b> 포인트 잔액·판매 정지·평점·사진 삭제는 SQL로 바꾸고
 * {@code version}을 올리지 않는다. 기본값대로 모든 컬럼을 쓰면 닉네임을 저장하는 사이 커밋된 값을 읽어 둔
 * 옛값이 덮고, {@code version}이 그대로라 낙관적 잠금도 잡지 못한다 — 쓴 포인트가 되살아나고 정지가 풀린다.
 */
@Entity
@DynamicUpdate
@Table(name = "`user`")
public class User extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 120)
    private String email;

    /** 비노출. 응답 DTO로 새어 나가지 않도록 게터를 두지 않고 {@link #matches} 안에서만 읽는다. */
    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    /** 비밀번호를 재설정한 시각. 한 번도 재설정하지 않았으면 NULL이다({@code ACC-AUTH-008}). */
    @Column(name = "password_changed_at")
    private Instant passwordChangedAt;

    @Column(nullable = false, length = 30)
    private String nickname;

    /** 가입 시 인증을 요구하지 않으므로 NULL을 허용한다({@code ACC-AUTH-001}). */
    @Column(name = "phone_number", length = 20)
    private String phoneNumber;

    @Column(name = "phone_verified_at")
    private Instant phoneVerifiedAt;

    /**
     * SSAFY 금융망이 발급한 사용자 키(2026-09-02 신설, {@code ACC-BANK-002}).
     *
     * <p><b>가입 시점에는 NULL이다.</b> 최초 계좌 연결에서 발급받아 채운다 — 구매만 하는 회원은
     * 계좌가 필요 없고, 가입 경로에 외부 제공자 의존성을 넣으면 가입이 무거워진다.
     * 제공자 식별자이므로 어떤 응답·로그에도 나가지 않는다(trade-api.md §1.8).
     */
    @Column(name = "ssafy_user_key", length = 60)
    private String ssafyUserKey;

    /** 프로필 사진 조회 키({@code ACC-PROF-006}). 사진이 없으면 NULL이고 교체할 때마다 새로 발급한다. */
    @Column(name = "profile_image_key", length = 36)
    private String profileImageKey;

    /** 리뷰가 하나도 없으면 NULL이다 — 0.00은 최저 평점이라 다른 뜻이다({@code ACC-REV-006}). */
    @Column(name = "review_score", precision = 3, scale = 2)
    private BigDecimal reviewScore;

    /** 리뷰가 없어도 NULL이 아니라 baseline 50이다({@code ACC-VIBE-001}). */
    @Column(name = "encore_vibe_score", nullable = false)
    private int encoreVibeScore = 50;

    @Enumerated(EnumType.STRING)
    @Column(name = "seller_status", nullable = false, length = 30)
    private SellerStatus sellerStatus = SellerStatus.ACTIVE;

    /** {@code TEMPORARILY_SUSPENDED}에서만 non-null이다({@code ACC-SANCT-001}). */
    @Column(name = "sell_suspended_until")
    private Instant sellSuspendedUntil;

    /** {@code point_transaction} 합계의 캐시. 원장은 별도 테이블이고 여기엔 캐시값만 둔다. */
    @Column(name = "point_balance", nullable = false)
    private int pointBalance;

    /**
     * 권한. 회원가입으로는 {@code USER}만 만들어지고 {@code ADMIN}은 초기 데이터로만 부여한다
     * ({@code ACC-AUTH-004}). 권한 승격 엔드포인트는 존재하지 않는다.
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Role role = Role.USER;

    @Version
    private int version;

    protected User() {
    }

    private User(String email, String passwordHash, String nickname) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.nickname = nickname;
    }

    /** 가입. 호출자는 해시만 넘긴다 — 이 클래스는 비밀번호 원문을 보지 않는다. */
    public static User signUp(String email, String passwordHash, String nickname) {
        return new User(email, passwordHash, nickname);
    }

    /**
     * 닉네임 변경. <b>사용자가 {@code user}를 바꾸는 유일한 경로다</b>({@code ACC-PROF-002}).
     *
     * <p>변경 이력을 저장하지 않는다. {@code version}은 JPA가 올린다 — 제재 판정과 정지 만료
     * 스케줄러는 이 토큰을 요구하지도 증가시키지도 않는다.
     */
    public void changeNickname(String newNickname) {
        this.nickname = newNickname;
    }

    /** 최초 계좌 연결에서 한 번 채운다. 이미 있으면 다시 부르지 않는다({@code ACC-BANK-002}). */
    public void linkSsafyUserKey(String userKey) {
        this.ssafyUserKey = userKey;
    }

    /**
     * 휴대전화 인증 성립. 번호와 시각을 함께 바꾼다 — <b>교체는 새 번호의 검증이 성공하는
     * 시점에만 일어난다</b>({@code ACC-PHONE-003}). 새 번호를 제출하기만 한 단계에서는
     * 이전 인증이 그대로 유지된다.
     */
    public void verifyPhone(String verifiedNumber, Instant at) {
        this.phoneNumber = verifiedNumber;
        this.phoneVerifiedAt = at;
    }

    /**
     * 비밀번호 교체. 호출자가 이미 해시한 값을 받는다 — 인코더를 엔터티가 들지 않는다.
     *
     * <p>{@code ACC-AUTH-002}는 그대로다. 저장되는 것은 솔트를 포함한 단방향 해시뿐이고
     * 원문도 해시도 어떤 응답·로그에도 나가지 않는다.
     */
    public void changePassword(String newPasswordHash, Instant at) {
        this.passwordHash = newPasswordHash;
        this.passwordChangedAt = at;
    }

    /**
     * 저장된 해시. <b>패키지 밖으로 나가지 않는다</b> — 게터를 package-private으로 두어
     * 응답 DTO나 다른 영역이 실수로 실을 수 없게 한다({@code ACC-AUTH-002}).
     */
    String passwordHash() {
        return passwordHash;
    }

    public Long getId() {
        return id;
    }

    /** <b>응답 DTO에 싣지 않는다</b>(trade-api.md §1.8 비노출). 금융망 요청 Header 전용이다. */
    public String getSsafyUserKey() {
        return ssafyUserKey;
    }

    public String getEmail() {
        return email;
    }

    public String getNickname() {
        return nickname;
    }

    public String getPhoneNumber() {
        return phoneNumber;
    }

    public Instant getPhoneVerifiedAt() {
        return phoneVerifiedAt;
    }

    public BigDecimal getReviewScore() {
        return reviewScore;
    }

    public int getEncoreVibeScore() {
        return encoreVibeScore;
    }

    public int getPointBalance() {
        return pointBalance;
    }

    public SellerStatus getSellerStatus() {
        return sellerStatus;
    }

    public Instant getSellSuspendedUntil() {
        return sellSuspendedUntil;
    }

    public Role getRole() {
        return role;
    }

    public int getVersion() {
        return version;
    }

    public String getProfileImageKey() {
        return profileImageKey;
    }

    /**
     * 사진 키를 바꾼다. {@code null}이면 삭제다.
     *
     * <p>파일 삭제는 이 메서드가 하지 않는다 — 삭제의 정본은 이 컬럼이고 파일 정리는
     * {@link UserImageStorage}의 최선노력이다({@code ACC-PROF-006}).
     */
    public void changeProfileImageKey(String newKey) {
        this.profileImageKey = newKey;
    }
}
