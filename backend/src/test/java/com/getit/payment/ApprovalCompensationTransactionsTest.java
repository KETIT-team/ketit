package com.getit.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.getit.contract.NotificationService;
import com.getit.matching.MatchingRepository;
import com.getit.order.OrderRepository;
import com.getit.refund.Refund;
import com.getit.refund.RefundRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 보상 환불 알림이 여는 탭만 본다. 카드 취소 자체는 {@code RefundExecutionTest}가 본다. */
class ApprovalCompensationTransactionsTest {

    @Test
    void 보상_환불은_finishAgent가_이미_종결한_에이전트라_지난_자동구매_탭을_가리킨다() {
        PaymentRepository paymentRepository = mock(PaymentRepository.class);
        RefundRepository refundRepository = mock(RefundRepository.class);
        MatchingRepository matchingRepository = mock(MatchingRepository.class);
        NotificationService notificationService = mock(NotificationService.class);

        Payment payment = Payment.forAgent(101L, 7L, 9L, 3L, 100_000, 1, 0, "PIN", "order-1");
        when(paymentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payment));
        when(refundRepository.findByPaymentId(1L)).thenReturn(Optional.empty());
        when(refundRepository.save(any(Refund.class))).thenAnswer(invocation -> invocation.getArgument(0));

        new ApprovalCompensationTransactions(
                paymentRepository, mock(OrderRepository.class), refundRepository, matchingRepository, notificationService)
                .compensate(1L, "pk-approved");

        verify(matchingRepository).finishAgent(eq(7L), eq("PAYMENT_FAILED"));
        // finishAgent가 위에서 에이전트를 이미 종결했다 — 알림은 지난 자동구매 탭을 가리켜야 한다.
        verify(notificationService).notify(
                eq(9L), eq("AUTO_PURCHASE_COMPENSATED"), eq(7L), anyString(), anyString(), eq("/my/purchases?tab=agents&sub=ended"));
        assertThat(payment.getProviderPaymentKey()).isEqualTo("pk-approved");
    }
    @Test
    void 사람이_산_결제의_보상은_자동구매가_아니라_그_매물을_가리킨다() {
        PaymentRepository paymentRepository = mock(PaymentRepository.class);
        RefundRepository refundRepository = mock(RefundRepository.class);
        MatchingRepository matchingRepository = mock(MatchingRepository.class);
        NotificationService notificationService = mock(NotificationService.class);

        // 수동·제안가 결제에는 에이전트가 없다. 자동구매 종류로 보내면 refId가 null이라 문자 이름표가
        // "[자동구매 #null]"이 되고 알림함에는 갈 곳이 없다.
        Payment payment = Payment.forHuman(101L, 9L, null, 100_000, 1, 0, "PIN", 0, "order-human", null, null);
        when(paymentRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(payment));
        when(refundRepository.findByPaymentId(2L)).thenReturn(Optional.empty());
        when(refundRepository.save(any(Refund.class))).thenAnswer(invocation -> invocation.getArgument(0));

        new ApprovalCompensationTransactions(
                paymentRepository, mock(OrderRepository.class), refundRepository, matchingRepository, notificationService)
                .compensate(2L, "pk-approved");

        verify(notificationService).notify(
                eq(9L), eq("PURCHASE_COMPENSATED"), eq(101L), anyString(), anyString(), eq("/tickets/101"));
    }
}
