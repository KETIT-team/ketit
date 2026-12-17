package com.getit.contract.stub;

import com.getit.contract.AccountAuthGateway;
import com.getit.contract.BankTransferGateway;
import com.getit.contract.CancellationPenaltyService;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ListingStateService;
import com.getit.contract.NotificationService;
import com.getit.contract.PriceOfferService;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 아직 구현되지 않은 접점을 채우는 임시 빈.
 *
 * <p><b>이 파일을 지울 필요가 없다.</b> 각 빈이 {@code @ConditionalOnMissingBean}이라,
 * 해당 인터페이스를 구현한 {@code @Service}가 생기는 순간 그쪽이 이기고 스텁은 물러난다.
 * 여덟 개가 다 구현되면 이 설정은 아무 빈도 만들지 않는다.
 *
 * <p>이게 있어야 세 영역이 서로를 기다리지 않는다. BE-2가 {@code ChatRoomService}를 주입받는
 * 코드를 먼저 써도 애플리케이션이 뜨고, 실제로 그 경로를 타는 테스트만 실패한다 —
 * "빈이 없어서 부팅 실패"와 "구현이 아직 없어서 그 경로만 실패"는 다른 문제다.
 *
 * <p>스텁을 호출하면 {@link UnsupportedOperationException}이 난다. 조용히 성공한 척하지 않는
 * 이유는, 미구현이 통합 테스트를 통과해 버리면 데모 당일에야 발견되기 때문이다.
 * <b>알림 스텁 하나만 예외다</b> — 그 이유는 해당 빈 메서드에 적어 두었다.
 */
@Configuration
public class ContractStubConfig {

    private static final Logger log = LoggerFactory.getLogger(ContractStubConfig.class);

    @Bean
    @ConditionalOnMissingBean(ListingStateService.class)
    public ListingStateService listingStateServiceStub() {
        return new ListingStateService() {
            @Override
            public void reserveForOffer(Long listingId, Long buyerId, Instant reservedUntil, int expectedVersion) {
                throw notImplemented("ListingStateService.reserveForOffer", "BE-2");
            }

            @Override
            public void releaseReservation(Long listingId) {
                throw notImplemented("ListingStateService.releaseReservation", "BE-2");
            }

            @Override
            public void reactivate(Long listingId, int expectedVersion) {
                throw notImplemented("ListingStateService.reactivate", "BE-2");
            }

            @Override
            public void suspendOnSale(Long sellerId) {
                throw notImplemented("ListingStateService.suspendOnSale", "BE-2");
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(PriceOfferService.class)
    public PriceOfferService priceOfferServiceStub() {
        return new PriceOfferService() {
            @Override
            public PayableOffer requirePayable(Long priceOfferId, Long buyerId) {
                throw notImplemented("PriceOfferService.requirePayable", "BE-3");
            }

            @Override
            public Optional<Long> findAccepted(Long listingId, Long buyerId, int unitPrice) {
                throw notImplemented("PriceOfferService.findAccepted", "BE-3");
            }

            @Override
            public void markPaid(Long priceOfferId) {
                throw notImplemented("PriceOfferService.markPaid", "BE-3");
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(CardPaymentGateway.class)
    public CardPaymentGateway cardPaymentGatewayStub() {
        return new CardPaymentGateway() {
            @Override
            public CardApproval approve(
                    String providerIdempotencyKey, String providerOrderId, String billingKey,
                    String customerKey, int amount) {
                throw notImplemented("CardPaymentGateway.approve", "BE-1");
            }

            @Override
            public CardApproval confirm(
                    String providerIdempotencyKey, String paymentKey, String providerOrderId, int amount) {
                throw notImplemented("CardPaymentGateway.confirm", "BE-1");
            }

            @Override
            public CardCancellation cancel(
                    String providerIdempotencyKey, String providerPaymentKey, Merchant merchant) {
                throw notImplemented("CardPaymentGateway.cancel", "BE-1");
            }

            @Override
            public CardApproval lookupByOrderId(String providerOrderId, Merchant merchant) {
                throw notImplemented("CardPaymentGateway.lookupByOrderId", "BE-1");
            }
        };
    }

    /**
     * 알림 스텁만 예외를 던지지 않는다.
     *
     * <p>다른 스텁은 시끄럽게 실패하는 것이 맞다 — 구현되지 않은 의존을 조용히 넘기면 잘못된
     * 결과가 커밋된다. 알림은 반대다. 승인 결과 확정 트랜잭션이 알림 저장을 <b>같은
     * 트랜잭션</b>에서 하기 때문에(SEQ-04), 여기서 예외를 던지면 이미 카드에 청구된 돈에
     * 대응하는 주문·매물·에이전트 전이가 통째로 롤백된다. 알림이 없는 것보다 훨씬 나쁘다.
     *
     * <p>그래서 이 하나만 로그로 물러선다. BE-1의 실제 구현이 들어오면
     * {@code @ConditionalOnMissingBean}으로 자동으로 교체된다.
     */
    @Bean
    @ConditionalOnMissingBean(NotificationService.class)
    public NotificationService notificationServiceStub() {
        return new NotificationService() {
            @Override
            public void notify(Long userId, String type, Long refId, String title, String body, String path) {
                log.warn("NotificationService가 아직 없어 알림을 버린다(BE-1). user={}, type={}, ref={}",
                        userId, type, refId);
            }

            @Override
            public void notifyInApp(Long userId, String type, Long refId, String title, String body) {
                log.warn("NotificationService가 아직 없어 알림을 버린다(BE-1). user={}, type={}, ref={}",
                        userId, type, refId);
            }

            @Override
            public void notifyChatMessage(Long userId, Long roomId, String title, String body) {
                log.warn("NotificationService가 아직 없어 채팅 알림을 버린다(BE-1). user={}, room={}",
                        userId, roomId);
            }

            @Override
            public void markChatRoomRead(Long userId, Long roomId, Instant createdBefore) {
                // 버린 알림뿐이라 읽음으로 바꿀 것도 없다.
            }

            @Override
            public void notifyPush(Long userId, String type, Long refId, String title, String body,
                    String path) {
                log.warn("NotificationService가 아직 없어 알림을 버린다(BE-1). user={}, type={}, ref={}",
                        userId, type, refId);
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(AccountAuthGateway.class)
    public AccountAuthGateway accountAuthGatewayStub() {
        return new AccountAuthGateway() {
            @Override
            public String ensureUserKey(String providerUserId) {
                throw notImplemented("AccountAuthGateway.ensureUserKey", "BE-1");
            }

            @Override
            public java.util.Optional<AccountHolder> lookupHolder(String userKey, String accountNo) {
                throw notImplemented("AccountAuthGateway.lookupHolder", "BE-1");
            }

            @Override
            public java.util.Optional<String> openDemoAccount(String userKey) {
                // 던지지 않는다. 자동 개설은 실패해도 가입이 성공해야 하는 부가 기능이고,
                // 키가 없는 로컬·테스트에서 빈 값은 "자동 개설 안 함"이라는 정상 상태다.
                return java.util.Optional.empty();
            }

            @Override
            public java.util.Optional<String> findAuthCode(
                    String userKey, String accountNo, String authText) {
                return java.util.Optional.empty();
            }

            @Override
            public com.getit.contract.ProviderOutcome openAuth(
                    String userKey, String institutionTxId, String accountNo, String authText) {
                throw notImplemented("AccountAuthGateway.openAuth", "BE-1");
            }

            @Override
            public CheckResult checkAuth(
                    String userKey, String institutionTxId, String accountNo,
                    String authText, String authCode) {
                throw notImplemented("AccountAuthGateway.checkAuth", "BE-1");
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(BankTransferGateway.class)
    public BankTransferGateway bankTransferGatewayStub() {
        return new BankTransferGateway() {
            @Override
            public TransferResult transfer(
                    String institutionTxId, String bankCode, String accountNo,
                    int amount, String summary) {
                throw notImplemented("BankTransferGateway.transfer", "BE-1");
            }

            @Override
            public TransferResult lookupHistory(
                    String bankCode, String accountNo, String summaryMarker) {
                throw notImplemented("BankTransferGateway.lookupHistory", "BE-1");
            }
        };
    }

    @Bean
    @ConditionalOnMissingBean(CancellationPenaltyService.class)
    public CancellationPenaltyService cancellationPenaltyServiceStub() {
        return (orderId, sellerId, amount) -> {
            throw notImplemented("CancellationPenaltyService.charge", "BE-1");
        };
    }

    private static UnsupportedOperationException notImplemented(String method, String owner) {
        return new UnsupportedOperationException(
                method + " 는 아직 구현되지 않았습니다. 담당은 " + owner + "입니다. "
                        + "구현체를 @Service로 만들면 이 스텁은 자동으로 물러납니다.");
    }
}
