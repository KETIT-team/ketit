package com.getit.contract;

import java.util.Optional;

/**
 * SSAFY 금융망 계좌 1원 인증. <b>구현은 BE-1(외부 제공자 클라이언트, {@code S15P21B105-22}),
 * 호출은 BE-1(연결계좌, {@code S15P21B105-41})이다.</b>
 *
 * <p>{@link BankTransferGateway}(정산 이체)와 같은 SSAFY 경계이므로 규칙도 같다 — 요청마다
 * 기관거래고유번호를 새로 채번하고, mutation은 {@code financial_operation} 마커를
 * {@code PREPARED → STARTED}로 커밋한 뒤에만 발행한다. 계약은
 * {@code docs/integrations/ssafy-card-payment-contract.md}, 절차는 trade-api.md §1.7 (2)다.
 *
 * <h2>마커가 붙는 호출과 아닌 호출이 갈린다</h2>
 * {@link #openAuth}와 {@link #checkAuth}만 마커를 쓴다. {@link #ensureUserKey}와
 * {@link #lookupHolder}는 돈이 움직이지 않고 반복해도 같은 값을 얻으므로 마커 없이 부른다
 * ({@code ACC-BANK-002}).
 *
 * <p>Header {@code userKey}는 <b>대상 계좌 소유자(판매자)의</b> {@code user.ssafy_user_key}다.
 * 플랫폼 키를 쓰는 정산 이체와 다른 지점이다(ERD §3.4).
 */
public interface AccountAuthGateway {

    /**
     * 제공자 사용자 키를 확보한다({@code POST /member}, 이미 있으면 {@code POST /member/search}).
     *
     * <p><b>멱등하다.</b> 재시도해도 언제나 같은 값을 얻고 돈이 움직이지 않으므로 마커가 없다.
     *
     * @param providerUserId 호출자가 만든 <b>네임스페이스 붙은</b> 식별자
     *                       ({@code LinkedAccountTransactions.providerUserId}). 회원 이메일을
     *                       그대로 보내면 흔한 주소가 다른 팀 앱에 선점돼 있어 생성도 조회도
     *                       실패한다. 이름은 제공자가 이 값에서 파생한다
     * @return 60자 사용자 키. 호출자가 {@code user.ssafy_user_key}에 보관한다
     */
    String ensureUserKey(String providerUserId);

    /**
     * 예금주를 조회한다({@code inquireDemandDepositAccountHolderName}).
     *
     * <p>1원 송금·검증 응답에는 예금주명이 없다. {@code holder_name}·{@code bank_code}의 정본은
     * 이 응답뿐이며 사용자 입력은 대상 확인용이다({@code AC-ACC-BANK-002}).
     *
     * @return 제공자가 계좌를 거절하면 비어 있다. 호출자는 422로 옮긴다
     */
    Optional<AccountHolder> lookupHolder(String userKey, String accountNo);

    /**
     * 데모용 수시입출금 계좌를 새로 연다({@code createDemandDepositAccount} + 데모 입금).
     *
     * <p><b>가입 자동 개설에만 쓴다</b>({@code S15P21B105-248}). 사용자가 자기 계좌를 손으로
     * 연결하는 경로는 이 메서드를 타지 않는다.
     *
     * <p>마커가 없다. 응답을 잃고 재시도하면 SSAFY에 계좌가 하나 더 생기지만,
     * 호출자가 {@code linked_account}를 먼저 보고 건너뛰므로 우리 DB에는 반영되지 않는다 —
     * 교육용 샌드박스에 참조되지 않는 계좌가 남을 뿐이다. 실 금융망이라면 마커가 필요하다.
     *
     * @return 제공자가 거절하거나 통신이 실패하면 비어 있다. 호출자는 자동 개설을 포기한다
     */
    Optional<String> openDemoAccount(String userKey);

    /**
     * 그 계좌의 거래내역에서 1원 인증코드를 읽는다({@code inquireTransactionHistoryList}).
     *
     * <p><b>우리가 연 계좌에만 통한다.</b> 사용자 소유 계좌의 거래내역은 조회 권한이 없다.
     * 이 메서드가 있는 이유는 인증을 <b>우회</b>하기 위해서가 아니라, 사람이 문자로 받아
     * 옮겨 적을 코드를 서버가 대신 읽어 {@link #checkAuth}를 정상 완주시키기 위해서다 —
     * {@code ACC-BANK-003}의 검증 절차는 그대로 지나간다.
     *
     * @param authText 적요 접두사. 이 값 뒤의 숫자 네 자리가 인증코드다
     * @return 적요를 못 찾거나 통신이 실패하면 비어 있다
     */
    Optional<String> findAuthCode(String userKey, String accountNo, String authText);

    /**
     * 1원을 보내 인증코드를 발급한다({@code openAccountAuth}).
     *
     * <p><b>{@code financial_operation.request_started_at}을 커밋한 뒤에만 부른다.</b> 응답을
     * 잃어도 재송금하지 않는다 — {@link #checkAuth}의 실패 사유로 도달 여부를 판별한다.
     *
     * @param institutionTxId 이 요청에만 쓰는 20자리. 마커가 채번한 값을 그대로 쓴다
     * @param authText        입금 적요에 실릴 서비스 상수. 저장하지 않는다
     */
    ProviderOutcome openAuth(
            String userKey, String institutionTxId, String accountNo, String authText);

    /**
     * 인증코드를 검증한다({@code checkAuthCode}).
     *
     * <p><b>{@code Header.responseCode}만으로 성공을 판정하지 않는다.</b> 정상 응답
     * ({@code H0000})에도 {@code REC.status}가 {@code SUCCESS}·{@code FAIL}로 갈린다. 구현체가
     * 두 값을 함께 보고 {@link CheckResult}를 정한다.
     *
     * @param authCode 사용자 입력 4자리. 저장하지 않는다
     */
    CheckResult checkAuth(
            String userKey, String institutionTxId, String accountNo,
            String authText, String authCode);

    /**
     * @param bankCode   제공자 응답 {@code bankCode}(3자)
     * @param holderName 제공자 응답 {@code userName}. 사용자 입력을 덮어쓴다
     */
    record AccountHolder(String bankCode, String holderName) {
    }

    /**
     * @param outcome {@link ProviderOutcome#UNKNOWN}이면 재호출하지 않고 호출자가
     *                {@code UNKNOWN} 마커로 남긴다
     * @param failure {@code FAILED}일 때만 non-null. 실패 사유가 <b>원 송금의 도달 여부</b>를
     *                말해 주므로 재송금 없이 복구를 판별할 수 있다
     */
    record CheckResult(ProviderOutcome outcome, AuthFailure failure) {

        public static CheckResult succeeded() {
            return new CheckResult(ProviderOutcome.SUCCEEDED, null);
        }

        public static CheckResult failed(AuthFailure failure) {
            return new CheckResult(ProviderOutcome.FAILED, failure);
        }

        public static CheckResult unknown() {
            return new CheckResult(ProviderOutcome.UNKNOWN, null);
        }
    }

    /** 제공자 오류코드를 도메인 사유로 옮긴 것. 코드 문자열은 구현체 밖으로 나가지 않는다. */
    enum AuthFailure {

        /** {@code A1086} 발급 기록 없음 — <b>원 송금이 도달하지 않았다.</b> */
        NOT_ISSUED,

        /** {@code A1087} 만료 — 도달했고 10분이 지났다. 계좌를 다시 연결해 재개시한다. */
        EXPIRED,

        /** {@code A1088} 코드 불일치 — 도달했고 사용자가 틀렸다. */
        MISMATCH
    }
}
