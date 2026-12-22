package com.getit.account;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * {@code linked_account} 저장소. 조회 축은 {@code ix_linked_account_verified (user_id, verified_at)}다.
 */
public interface LinkedAccountRepository extends JpaRepository<LinkedAccount, Long> {

    /**
     * 같은 회원·같은 계좌번호 행({@code ux_linked_account_user_no}). 인증된 행이면 중복 연결이고,
     * 인증되지 않은 행이면 다시 연결할 때 그 행으로 1원 인증을 다시 시작한다.
     */
    Optional<LinkedAccount> findByUserIdAndAccountNo(Long userId, String accountNo);

    /**
     * 그 회원의 인증 완료 계좌. <b>최대 1건이다</b>({@code ACC-BANK-001}) — 교체가
     * 검증 통과 시점에 원자적으로 일어나므로 2건이 되는 순간이 없다.
     */
    Optional<LinkedAccount> findFirstByUserIdAndVerifiedAtIsNotNull(Long userId);

    /** 인증되지 않은 계좌 전부. 교체로 풀린 계좌·오타 계좌가 쌓이지만 회원당 몇 건이다. */
    List<LinkedAccount> findByUserIdAndVerifiedAtIsNull(Long userId);
}
