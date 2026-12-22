package com.getit.account;

import com.getit.account.dto.LinkAccountRequest;
import com.getit.account.dto.LinkedAccountResponse;
import com.getit.contract.AccountAuthGateway.AccountHolder;
import com.getit.contract.NotificationService;
import com.getit.contract.ProviderOutcome;
import com.getit.finance.FinancialOperation;
import com.getit.finance.FinancialOperationRepository;
import com.getit.finance.FinancialOperationStatus;
import com.getit.finance.OperationType;
import com.getit.finance.OwnerType;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link LinkedAccountService}가 외부 호출 사이사이에 커밋하는 짧은 트랜잭션들.
 *
 * <p><b>이 클래스가 따로 있는 이유는 커밋 시점 때문이다.</b> SSAFY 금융망에는 멱등 보장이 없어
 * 마커를 <b>호출 전에</b> 커밋해야 하는데({@code trade-api.md} §1.7 (2)), 호출자와 같은
 * 트랜잭션 안에 있으면 그 커밋이 호출 뒤로 밀려 의미가 사라진다. 그래서 전부
 * {@link Propagation#REQUIRES_NEW}이고 메서드 하나가 커밋 하나다.
 *
 * <p>여기서 제공자를 부르지 않는다. 이 클래스는 DB만 만진다.
 */
@Component
public class LinkedAccountTransactions {

    /** 제공자 회원 ID의 도메인. 우리 것이라는 표시이고 실제로 메일이 가지 않는다. */
    private static final String PROVIDER_DOMAIN = "getit.ssafy";

    private final LinkedAccountRepository linkedAccountRepository;
    private final FinancialOperationRepository operationRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;

    public LinkedAccountTransactions(
            LinkedAccountRepository linkedAccountRepository,
            FinancialOperationRepository operationRepository,
            UserRepository userRepository,
            NotificationService notificationService) {
        this.linkedAccountRepository = linkedAccountRepository;
        this.operationRepository = operationRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
    }

    @Transactional(readOnly = true)
    public String currentUserKey(Long userId) {
        return userRepository.findById(userId).map(User::getSsafyUserKey).orElse(null);
    }

    /**
     * 제공자에 보낼 사용자 식별자. <b>회원 이메일을 그대로 보내지 않는다.</b>
     *
     * <p>SSAFY 회원 ID는 교육용 API <b>전체에서</b> 전역 유일이다. 그런데 조회
     * ({@code /member/search})는 <b>우리 apiKey에 속한 회원만</b> 본다. 그래서
     * {@code test@naver.com}처럼 흔한 주소를 다른 팀이 이미 선점했으면 생성은
     * {@code E4002}("이미 존재"), 조회는 {@code E4003}("존재하지 않음")이 되어 어느 쪽으로도
     * 키를 얻지 못하고, 그 회원은 <b>영영</b> 계좌를 연결하지 못한다. 실제로 겪었다.
     *
     * <p>{@code user.id}를 붙여 우리 네임스페이스에 가둔다. 같은 회원은 언제 불러도 같은 값을
     * 만들므로 {@code ensureUserKey}의 멱등성은 그대로다. 로컬파트를 남기는 것은 제공자가
     * 거기서 예금주명을 파생하기 때문이다 — {@code u14}보다 {@code test-14}가 읽힌다.
     */
    @Transactional(readOnly = true)
    public String providerUserId(Long userId) {
        return providerUserId(userId, userRepository.findById(userId).orElseThrow().getEmail());
    }

    /** 조회와 분리해 둔 순수 계산. 규칙이 좁고 어긋나기 쉬워 테스트가 여기에 붙는다. */
    static String providerUserId(Long userId, String email) {
        int at = email.indexOf('@');
        String local = at < 0 ? email : email.substring(0, at);
        // 제공자가 받아들이는 문자만 남긴다. 전부 걸러져도 user.id만으로 유일하다.
        local = local.replaceAll("[^A-Za-z0-9._-]", "");
        if (local.length() > 20) {
            local = local.substring(0, 20);
        }
        return (local.isEmpty() ? "u" : local) + "-" + userId + "@" + PROVIDER_DOMAIN;
    }

    /** 제공자 사용자 키를 보관한다. 가입이 아니라 <b>최초 계좌 연결</b> 시점이다({@code ACC-BANK-002}). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void storeUserKey(Long userId, String userKey) {
        userRepository.findById(userId).orElseThrow().linkSsafyUserKey(userKey);
    }

    /** 인증 전 행을 커밋한다. 예금주 조회보다 <b>앞선다</b>(trade-api.md §2 부수효과 2). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long createPending(Long userId, LinkAccountRequest request) {
        return linkedAccountRepository.save(LinkedAccount.pending(
                userId, request.bankCode(), request.accountNo(), request.holderName())).getId();
    }

    /** 금융망 응답으로 예금주·은행 코드를 확정한다. 사용자 입력을 이긴다({@code AC-ACC-BANK-002}). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void applyHolder(Long accountId, AccountHolder holder) {
        linkedAccountRepository.findById(accountId).orElseThrow()
                .applyProviderHolder(holder.bankCode(), holder.holderName());
    }

    /**
     * 마커를 {@code PREPARED}로 만들고 곧바로 {@code STARTED}로 옮겨 커밋한다.
     *
     * <p><b>이 커밋이 끝난 뒤에만 외부 호출이 나간다.</b> 응답을 잃어도 이 행이 "보냈다"를
     * 증언하므로 재송금하지 않고 조회·검증 실패 사유로 판별한다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public FinancialOperation startOperation(
            Long accountId, OperationType operationType, Long parentOperationId) {

        FinancialOperation operation = FinancialOperation.prepared(
                OwnerType.LINKED_ACCOUNT, accountId, operationType, parentOperationId);
        operation.start(Instant.now());
        return operationRepository.save(operation);
    }

    /**
     * 코드 검증 한 번의 마커를 적는다. 그 코드의 횟수를 다 썼으면 적지 않는다({@code ACC-BANK-003}).
     *
     * <p><b>횟수를 세는 일과 마커를 적는 일이 한 트랜잭션이어야 한다.</b> 먼저 세고 나중에 적으면, 한꺼번에 보낸
     * 요청이 모두 "아직 0번 틀렸다"를 읽고 5번보다 많은 코드를 시험한다. 송금 작업 행을 잠가 같은 코드의 검증을
     * 한 줄로 세우고, <b>답을 기다리는 검증도 함께 센다</b> — 그것까지 틀리면 한도를 넘기 때문이다.
     *
     * @return 제공자에 보내도 되는 마커. 횟수를 다 썼으면 빈 값
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<FinancialOperation> startCheck(Long accountId, Long openOperationId, int maxFailures) {
        // 잠금이 첫 조회여야 한다. 일반 조회를 먼저 하면 스냅숏이 고정돼 앞 요청이 적은 마커가 보이지 않는다.
        operationRepository.findByIdForUpdate(openOperationId).orElseThrow();
        long used = operationRepository
                .findByOwnerTypeAndOwnerIdOrderByIdAsc(OwnerType.LINKED_ACCOUNT, accountId).stream()
                .filter(o -> o.getOperationType() == OperationType.ACCOUNT_AUTH_CHECK)
                .filter(o -> openOperationId.equals(o.getParentOperationId()))
                .filter(o -> o.getStatus() == FinancialOperationStatus.FAILED
                        || o.getStatus() == FinancialOperationStatus.STARTED)
                .count();
        if (used >= maxFailures) {
            return Optional.empty();
        }
        FinancialOperation check = FinancialOperation.prepared(
                OwnerType.LINKED_ACCOUNT, accountId, OperationType.ACCOUNT_AUTH_CHECK, openOperationId);
        check.start(Instant.now());
        return Optional.of(operationRepository.save(check));
    }

    /** 호출 결과를 마커에 남긴다. {@code UNKNOWN}은 관리자 대사({@code S15P21B105-42})가 해소한다. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void settleOperation(Long operationId, ProviderOutcome outcome) {
        FinancialOperation operation = operationRepository.findById(operationId).orElseThrow();
        switch (outcome) {
            case SUCCEEDED -> operation.succeed(null);
            case FAILED -> operation.fail();
            case UNKNOWN -> operation.markUnknown();
        }
    }

    /**
     * 인증을 확정하고 <b>같은 트랜잭션에서</b> 기존 인증 계좌를 지운다({@code ACC-BANK-004}).
     *
     * <p>한 트랜잭션이어야 인증 완료 계좌가 0건이거나 2건인 순간이 생기지 않는다. 기존 행은
     * <b>지우지 않고</b> 인증만 해제한다 — {@code settlement.linked_account_id}가 그 행을 FK로
     * 참조하므로, 그 계좌로 이미 나간 정산이 있으면 삭제가 막힌다({@code AC-ACC-BANK-004}가
     * 교체 전 정산이 A로 실행된 경우를 명시한다). 남은 행은 받을 코드가 없어 {@code pending}으로
     * 보이지 않고, 같은 번호를 다시 연결하면 그 행으로 1원 인증을 다시 시작한다.
     *
     * <p>같은 회원의 두 계좌가 동시에 확정되면 서로의 결과를 보지 못해 둘 다 인증된 채 남는다. 그래서 회원 행을
     * 잠가 한 줄로 세운다. 기다리는 동안 커밋된 결과가 보이도록 {@code READ_COMMITTED}로 읽는다.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public LinkedAccountResponse markVerified(Long accountId) {
        LinkedAccount account = linkedAccountRepository.findById(accountId).orElseThrow();
        userRepository.findByIdForUpdate(account.getUserId()).orElseThrow();
        linkedAccountRepository.findFirstByUserIdAndVerifiedAtIsNotNull(account.getUserId())
                .filter(previous -> !previous.getId().equals(accountId))
                .ifPresent(LinkedAccount::unverify);
        account.verify(Instant.now());

        // 알림은 이 트랜잭션 안에서 저장하고, 채널 발송은 트랜잭션 밖 스케줄러가 한다
        // (trade-api.md §2 부수효과 3, AP-NOTIFY-001). notify(...)는 그 저장만 하고 반환하므로
        // 여기서 그냥 부른다.
        notificationService.notify(account.getUserId(), "LINKED_ACCOUNT_VERIFIED", accountId,
                "계좌 인증이 완료되었습니다",
                "정산 대금은 이 계좌로 입금됩니다. 마이페이지에서 확인할 수 있습니다.",
                // 프론트에 연결계좌 전용 화면이 아직 없다(App.tsx). 마이페이지로 보낸다.
                "/my");
        return LinkedAccountResponse.from(account);
    }

    @Transactional(readOnly = true)
    public LinkedAccountResponse read(Long accountId) {
        return LinkedAccountResponse.from(
                linkedAccountRepository.findById(accountId).orElseThrow());
    }
}
