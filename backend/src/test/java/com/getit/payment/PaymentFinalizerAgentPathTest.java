package com.getit.payment;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.getit.agent.AgentRepository;
import com.getit.contract.ChatRoomService;
import com.getit.contract.NotificationService;
import com.getit.contract.PointService;
import com.getit.contract.PriceOfferService;
import com.getit.matching.MatchingRepository;
import com.getit.order.OrderRepository;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 알림이 여는 탭만 본다. 명확한 거절은 에이전트를 종결하니 지난 자동구매 탭, 미확정 보류는
 * 에이전트를 건드리지 않으니 진행 중 탭이어야 한다 — 둘을 갈랐던 {@code agentPath} 회귀 방지.
 */
class PaymentFinalizerAgentPathTest {

    private final PaymentRepository paymentRepository = mock(PaymentRepository.class);
    private final MatchingRepository matchingRepository = mock(MatchingRepository.class);
    private final NotificationService notificationService = mock(NotificationService.class);
    private final PaymentFinalizer finalizer = new PaymentFinalizer(
            paymentRepository, mock(OrderRepository.class), mock(AgentRepository.class),
            matchingRepository, notificationService, mock(ChatRoomService.class),
            mock(PointService.class), mock(PriceOfferService.class));

    @Test
    void 명확한_거절은_에이전트를_종결하고_지난_자동구매_탭을_가리킨다() {
        Payment payment = Payment.forAgent(101L, 7L, 9L, 3L, 100_000, 1, 0, "PIN", "order-1");
        when(paymentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(payment));

        finalizer.finalizeFailure(1L);

        verify(matchingRepository).finishAgent(eq(7L), eq("PAYMENT_FAILED"));
        verify(notificationService).notify(
                eq(9L), eq("AUTO_PURCHASE_PAYMENT_FAILED"), eq(7L), anyString(), anyString(),
                eq("/my/purchases?tab=agents&sub=ended"));
    }

    @Test
    void 미확정_보류는_에이전트를_건드리지_않고_진행_중_탭을_가리킨다() {
        Payment payment = Payment.forAgent(101L, 7L, 9L, 3L, 100_000, 1, 0, "PIN", "order-2");
        when(paymentRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(payment));

        finalizer.markReviewRequired(2L);

        verify(notificationService).notify(
                eq(9L), eq("AUTO_PURCHASE_REVIEW_REQUIRED"), eq(7L), anyString(), anyString(), eq("/my/purchases?tab=agents"));
    }
}
