package com.getit.finance;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FinancialOperationRepository extends JpaRepository<FinancialOperation, Long> {

    /**
     * 이 애그리게이트에 딸린 작업들. 재시작 후 "이미 보냈는지"를 판단하는 근거다.
     *
     * <p>{@code ix_fin_op_owner}를 탄다.
     */
    List<FinancialOperation> findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType ownerType, Long ownerId);

    List<FinancialOperation> findByOwnerTypeAndOwnerIdInOrderByIdAsc(
            OwnerType ownerType, Collection<Long> ownerIds);
}
