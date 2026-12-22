package com.getit.finance;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FinancialOperationRepository extends JpaRepository<FinancialOperation, Long> {

    /**
     * 이 애그리게이트에 딸린 작업들. 재시작 후 "이미 보냈는지"를 판단하는 근거다.
     *
     * <p>{@code ix_fin_op_owner}를 탄다.
     */
    List<FinancialOperation> findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType ownerType, Long ownerId);

    /**
     * 작업 하나를 배타 잠금으로 읽는다. 1원 인증이 한 코드의 검증 횟수를 세고 새 검증을 적는 동안, 같은 코드의
     * 다른 검증이 끼어들지 못하게 할 때 쓴다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from FinancialOperation o where o.id = :id")
    Optional<FinancialOperation> findByIdForUpdate(@Param("id") Long id);

    List<FinancialOperation> findByOwnerTypeAndOwnerIdInOrderByIdAsc(
            OwnerType ownerType, Collection<Long> ownerIds);
}
