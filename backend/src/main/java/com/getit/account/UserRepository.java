package com.getit.account;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code user} 저장소.
 */
public interface UserRepository extends JpaRepository<User, Long> {

    Optional<User> findByEmail(String email);

    /**
     * 회원 행 하나를 배타 잠금으로 읽는다.
     *
     * <p><b>리뷰 작성이 판매자 행에 이것부터 건다.</b> 그러지 않으면 같은 판매자에게 동시에
     * 리뷰가 달릴 때 InnoDB 데드락이 난다 — {@code review} INSERT가 FK 검사로 판매자
     * {@code user} 행에 공유 잠금을 잡고, 이어서 두 트랜잭션이 같은 행에 배타 잠금을
     * 요청하면서 서로를 기다린다. 실제로 동시 요청 테스트가 500(Deadlock)으로 깨져서
     * 발견했다. 순서를 "먼저 배타 잠금, 그다음 INSERT"로 고정하면 뒤에 온 요청이 앞에서
     * 기다린다.
     *
     * <p>잠그는 것은 <b>행 하나</b>이고 잠금 구간 안에서 외부 호출을 하지 않는다
     * (docs/conventions/backend-spring-convention.md §5.2).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);

    /**
     * 지금 커밋돼 있는 비밀번호 해시. 로그인이 세션을 만들기 직전에 다시 본다({@code ACC-AUTH-008}).
     *
     * <p>공유 잠금으로 읽는다. 재설정이 같은 행을 바꾸는 중이면 그 커밋을 기다렸다가 새 해시를 받고, 로그인이 먼저면
     * 재설정이 로그인의 커밋을 기다렸다가 방금 만든 세션까지 폐기한다.
     */
    @Query(value = "SELECT password_hash FROM `user` WHERE id = :id FOR SHARE", nativeQuery = true)
    Optional<String> currentPasswordHash(@Param("id") Long id);

    boolean existsByEmail(String email);

    /**
     * 그 번호를 이미 인증한 <b>다른</b> 계정이 있는지({@code ACC-PHONE-003}).
     *
     * <p>빠른 거절일 뿐이고 최종 판정은 유니크 인덱스 {@code ux_user_phone_verified}가 한다. 인증된
     * 행에만 걸리는 함수 인덱스라 미인증 번호는 여러 계정에 같아도 된다(ERD §3.1).
     */
    boolean existsByPhoneNumberAndPhoneVerifiedAtIsNotNullAndIdNot(String phoneNumber, Long id);

    /**
     * 그 번호를 인증한 회원이 있는가. 가입은 아직 회원이 없어 {@code IdNot} 변형을 쓸 수 없다.
     *
     * <p>이것도 빠른 거절이다. 최종 판정은 {@code ux_user_phone_verified}가 한다({@code ACC-PHONE-003}).
     */
    boolean existsByPhoneNumberAndPhoneVerifiedAtIsNotNull(String phoneNumber);

    /** 그 번호를 인증한 회원. 비밀번호 찾기가 번호만으로 계정을 특정한다({@code ACC-PHONE-003}). */
    Optional<User> findByPhoneNumberAndPhoneVerifiedAtIsNotNull(String phoneNumber);

    /**
     * 리뷰가 만드는 두 캐시값을 함께 쓴다.
     *
     * <p><b>벌크 UPDATE인 것이 의도다.</b> 엔터티의 세터로 바꾸면 {@code @Version}이 딸려 올라가는데,
     * §5는 "{@code user.version}은 증가하지 않는다"고 규정한다 — 두 값은 사용자 변경 대상이
     * 아니고 닉네임 동시성과 경쟁하지 않는다. JPQL 벌크 갱신은 {@code version}을 건드리지 않는다.
     *
     * <p><b>앙코르 지수는 델타를 문장 안에서 더한다.</b> 애플리케이션이 현재 값을 읽어 더한 값을
     * 쓰면, 같은 판매자에게 동시에 리뷰가 달릴 때 둘 다 같은 값을 읽고 하나의 델타가 조용히
     * 사라진다. {@code review_score}는 전체 평균 재계산이라 스스로 복구되지만
     * {@code encore_vibe_score}는 누적이고 리뷰는 수정·삭제가 없어({@code ACC-REV-004})
     * 그 오차가 영구적이다. 클램프도 같은 문장에서 한다({@code ACC-VIBE-001}).
     *
     * <p>영속성 컨텍스트를 비우므로({@code clearAutomatically}) 호출 이후 같은 트랜잭션에서
     * 그 {@code User}를 다시 읽으면 갱신된 값이 온다.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update User u
               set u.reviewScore = :reviewScore,
                   u.encoreVibeScore =
                       greatest(:minVibe, least(:maxVibe, u.encoreVibeScore + :vibeDelta))
             where u.id = :id
            """)
    void applyReviewAggregates(
            @Param("id") Long id,
            @Param("reviewScore") java.math.BigDecimal reviewScore,
            @Param("vibeDelta") int vibeDelta,
            @Param("minVibe") int minVibe,
            @Param("maxVibe") int maxVibe);

    boolean existsByNickname(String nickname);

    /** 그 닉네임을 쓰는 <b>다른</b> 회원이 있는지. 콜레이션이 대소문자를 구분하지 않아 자기 행을 빼고 본다. */
    boolean existsByNicknameAndIdNot(String nickname, Long id);

    /** 사진 조회 경로의 역방향 조회({@code ACC-PROF-006}). 키에서 파일 경로를 바로 만들지 않고 회원을 먼저 찾는다. */
    Optional<User> findByProfileImageKey(String profileImageKey);

    /**
     * 프로필 사진 삭제 전용 벌크 갱신({@code ACC-PROF-006}).
     *
     * <p><b>엔터티 세터 대신 벌크 UPDATE를 쓰는 이유가 있다.</b> account-api.md의 DELETE
     * 계약이 "{@code version}을 증가시키지 않는다"고 명시한다 — 알림도 외부 호출도 없는
     * 삭제 하나 때문에 그다음 닉네임 저장이 409로 튀는 것을 피하려는 것이다. 세터로
     * {@code profileImageKey}를 바꾸고 {@code save}하면 {@code @Version} 필드가 다른 컬럼과
     * 무관하게 항상 올라가므로, {@code applyReviewAggregates}와 같은 방식으로 JPQL 벌크
     * 갱신을 쓴다.
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update User u set u.profileImageKey = null where u.id = :id")
    void clearProfileImageKey(@Param("id") Long id);
}
