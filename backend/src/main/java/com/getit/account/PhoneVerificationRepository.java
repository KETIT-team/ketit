package com.getit.account;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * {@code phone_verification} 저장소.
 *
 * <p>조회 기준이 회원이 아니라 <b>번호</b>다. 가입과 비밀번호 찾기가 로그인 전 경로라
 * 회원을 모르기 때문이다.
 */
public interface PhoneVerificationRepository extends JpaRepository<PhoneVerification, Long> {

    /**
     * 인증 건 하나를 배타 잠금으로 읽는다({@code UserRepository.findByIdForUpdate}와 같은 패턴).
     *
     * <p><b>가입이 이것부터 건다.</b> 같은 {@code phoneVerificationId}로 동시에 들어온 두
     * 가입이 평범한 조회로는 둘 다 {@code consumed_at == NULL}을 보고 통과한다. 인증된 번호의
     * 유니크 인덱스(V29)가 마지막에 막아 주지만, 여기서 줄을 세워야 늦은 쪽이 "이미 쓴 인증"이라는
     * 맞는 이유를 듣는다({@code ACC-PHONE-003}).
     *
     * <p>잠그는 것은 행 하나이고 잠금 구간 안에서 외부 호출을 하지 않는다
     * (docs/conventions/backend-spring-convention.md §5.2).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from PhoneVerification v where v.id = :id")
    Optional<PhoneVerification> findByIdForUpdate(@Param("id") Long id);

    /** 같은 번호·같은 목적으로 아직 살아 있는 건. 새로 발급할 때 전부 밀어낸다. */
    List<PhoneVerification> findByPhoneNumberAndPurposeAndConsumedAtIsNull(
            String phoneNumber, VerificationPurpose purpose);

    /**
     * 그 회원이 시작해 두고 끝내지 않은 번호 교체를 버린다({@code ACC-AUTH-008}). 비밀번호는 교체를 시작할 때만
     * 확인하므로, 남겨 두면 옛 비밀번호로 시작한 교체가 재설정 뒤에 성립한다.
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update PhoneVerification v set v.consumedAt = :now
            where v.userId = :userId and v.purpose = com.getit.account.VerificationPurpose.CHANGE
              and v.consumedAt is null
            """)
    int discardPendingChanges(@Param("userId") Long userId, @Param("now") Instant now);

    /** 그 번호가 {@code since} 이후에 발급받은 건수. 발급 남용 차단에 쓴다. */
    long countByPhoneNumberAndCreatedAtAfter(String phoneNumber, Instant since);
}
