package com.getit.account;

import com.getit.account.dto.LinkAccountRequest;
import com.getit.account.dto.LinkedAccountResponse;
import com.getit.account.dto.VerifyAuthCodeRequest;
import com.getit.contract.AccountAuthGateway;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 가입 직후 데모 계좌를 열고 1원 인증까지 끝낸다({@code S15P21B105-248}).
 *
 * <h2>인증을 우회하지 않는다</h2>
 * 우리가 연 계좌라 거래내역에서 인증코드를 읽을 수 있다. 그래서 사람이 은행 앱을 열고
 * 적요를 옮겨 적는 그 한 걸음만 서버가 대신하고, {@code ACC-BANK-001~004}의 절차와
 * {@code financial_operation} 마커 규율은 {@link LinkedAccountService}의 본문을 그대로 탄다.
 * 예외 경로를 만들지 않은 것이 이 클래스의 핵심이다.
 *
 * <h2>실패는 삼킨다</h2>
 * <b>가입은 이미 커밋됐다.</b> 여기서 예외를 밖으로 내보내면 계좌를 못 열었다는 이유로
 * 멀쩡히 만들어진 회원에게 5xx가 나간다. 계좌가 없으면 사용자는 마이페이지에서 기존 수동
 * 연결 경로를 그대로 쓸 수 있으므로, 실패는 경고 로그로 끝낸다.
 *
 * <p>재시도가 없다. 실패한 회원은 자동 계좌 없이 남고 수동 연결로 메운다.
 * 재시도가 필요해지면 {@code linked_account}가 없는 회원을 훑는 스케줄러를 붙이면 된다.
 */
@Component
public class AutoLinkedAccountProvisioner {

    private static final Logger log = LoggerFactory.getLogger(AutoLinkedAccountProvisioner.class);

    /**
     * 계좌 개설 응답에는 은행 코드가 없다. 이 값은 조회 대상 확인용 입력일 뿐이고 저장값은
     * 예금주 조회 응답이 덮어쓴다({@code AC-ACC-BANK-002}).
     */
    private static final String PLACEHOLDER_BANK_CODE = "001";

    private final LinkedAccountService linkedAccountService;
    private final LinkedAccountTransactions transactions;
    private final LinkedAccountRepository linkedAccountRepository;
    private final AccountAuthGateway gateway;
    private final boolean enabled;

    public AutoLinkedAccountProvisioner(
            LinkedAccountService linkedAccountService,
            LinkedAccountTransactions transactions,
            LinkedAccountRepository linkedAccountRepository,
            AccountAuthGateway gateway,
            @Value("${getit.ssafy.auto-open-account:true}") boolean enabled) {
        this.linkedAccountService = linkedAccountService;
        this.transactions = transactions;
        this.linkedAccountRepository = linkedAccountRepository;
        this.gateway = gateway;
        this.enabled = enabled;
    }

    /**
     * 가입 트랜잭션이 <b>커밋된 뒤에</b> 부른다. 외부 호출을 트랜잭션 안에 넣으면 커넥션을
     * 쥔 채 제공자를 기다리게 되고, 무엇보다 마커 커밋과 외부 호출의 선후가 무너진다.
     */
    public void provision(Long userId) {
        if (!enabled) {
            return;
        }
        try {
            openAndVerify(userId);
        } catch (RuntimeException e) {
            // 넓게 잡는 것이 의도다. 무엇이 터지든 가입 응답은 성공이어야 한다.
            log.warn("가입 자동 계좌 개설에 실패했다. 수동 연결 경로는 그대로 쓸 수 있다. userId={}",
                    userId, e);
        }
    }

    private void openAndVerify(Long userId) {
        if (linkedAccountRepository.findFirstByUserIdAndVerifiedAtIsNotNull(userId).isPresent()) {
            return;
        }

        // 1. 사용자 키. link()도 같은 일을 하지만 계좌를 열려면 그전에 있어야 한다.
        //    여기서 보관해 두면 link()는 이미 있는 키를 보고 제공자를 다시 부르지 않는다.
        String userKey = transactions.currentUserKey(userId);
        if (userKey == null) {
            userKey = gateway.ensureUserKey(transactions.providerUserId(userId));
            transactions.storeUserKey(userId, userKey);
        }

        // 2. 계좌 개설. 못 열면 여기서 끝이다 — 연결할 대상이 없다.
        Optional<String> opened = gateway.openDemoAccount(userKey);
        if (opened.isEmpty()) {
            log.info("데모 계좌를 열지 못해 자동 연결을 건너뛴다. userId={}", userId);
            return;
        }
        String accountNo = opened.get();

        // 3. 여기서부터는 사용자가 손으로 하는 것과 완전히 같은 경로다. 1원도 실제로 나간다.
        LinkedAccountResponse pending = linkedAccountService.link(
                userId, new LinkAccountRequest(PLACEHOLDER_BANK_CODE, accountNo, "예금주"));

        // 4. 사람이 은행 앱에서 읽을 코드를 거래내역에서 대신 읽는다.
        Optional<String> code =
                gateway.findAuthCode(userKey, accountNo, LinkedAccountService.AUTH_TEXT);
        if (code.isEmpty()) {
            // 계좌와 인증 대기 행은 남는다. 사용자가 마이페이지에서 코드를 넣어 끝낼 수 있다.
            log.info("인증코드를 읽지 못해 인증 대기로 둔다. userId={}, linkedAccountId={}",
                    userId, pending.id());
            return;
        }

        linkedAccountService.verify(userId, pending.id(), new VerifyAuthCodeRequest(code.get()));
        log.info("가입 자동 계좌 개설·인증 완료. userId={}", userId);
    }
}
