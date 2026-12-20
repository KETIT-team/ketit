package com.getit.contract;

/**
 * SSAFY 금융망 계좌 이체. <b>구현은 BE-1(외부 제공자 클라이언트), 호출은 BE-2(정산)다.</b>
 *
 * <h2>카드 경계와 정반대로 다뤄야 한다</h2>
 * {@link CardPaymentGateway}(토스페이먼츠)는 {@code Idempotency-Key}가 진짜 멱등성을 보장해서
 * <b>재시도마다 같은 키를 재사용</b>하면 원 응답이 재생된다. SSAFY에는 그 보장이 없다.
 * 그래서 이쪽은 정반대다.
 *
 * <ul>
 *   <li><b>요청마다 새 기관거래고유번호를 채번한다.</b> 같은 값을 재사용하면 중복 거절이 난다.</li>
 *   <li><b>이체를 발행하기 전에 {@code financial_operation} 마커를 커밋한다</b>
 *       ({@code PREPARED → STARTED}). 응답을 잃었을 때 "보냈는지"를 알 방법이 그것뿐이다.</li>
 *   <li><b>응답이 유실되면 재이체하지 않는다.</b> 거래 내역 조회로만 대사한다
 *       ({@link #lookupHistory}). 재이체하면 두 번 보낸다.</li>
 * </ul>
 *
 * <p>두 규칙을 섞으면 한쪽은 이중 결제, 다른 쪽은 중복 거절이 난다. 그래서 인터페이스를
 * 나눠 두었다 — 한 인터페이스에 두 규칙을 담으면 호출자가 어느 쪽인지 헷갈린다.
 */
public interface BankTransferGateway {

    /**
     * 플랫폼 정산 계좌 → 판매자 인증 계좌로 1회 이체한다.
     *
     * <p><b>{@code financial_operation.request_started_at}을 커밋한 뒤에만 부른다.</b>
     *
     * @param institutionTxId 이 요청에만 쓰는 20자리 기관거래고유번호. 재시도는 새 값을 쓴다
     * @param summary         이체 요약 텍스트. {@code settlement.provider_request_id}를 실어
     *                        응답 유실 시 거래 내역에서 원거래를 찾는다
     * @return 이체 결과. {@link ProviderOutcome#UNKNOWN}이면 재이체 금지
     */
    TransferResult transfer(
            String institutionTxId, String bankCode, String accountNo, int amount, String summary);

    /**
     * 거래 내역에서 원거래를 찾는다({@code inquireTransactionHistoryList}).
     *
     * <p>유실 응답의 <b>유일한</b> 대사 수단이다. 조회 전용이므로 반복해도 이체를 만들지 않는다.
     *
     * <p>찾으면 {@link ProviderOutcome#SUCCEEDED}, 찾지 못하거나 조회가 안 되면
     * {@link ProviderOutcome#UNKNOWN}이다. 내역에 없다는 것은 안 보냈다는 증거가 아니므로
     * {@link ProviderOutcome#FAILED}를 돌려주지 않는다.
     * 그래도 판별이 안 되면 호출자가 {@code REVIEW_REQUIRED}로 넘긴다.
     *
     * @param summaryMarker 이체 시 실었던 요약 텍스트. 이 값으로 원거래를 식별한다
     */
    TransferResult lookupHistory(String bankCode, String accountNo, String summaryMarker);

    /**
     * @param providerTransactionId 성공 시 제공자 거래 식별자. 아니면 {@code null}
     * @param failureCode           {@link ProviderOutcome#FAILED}일 때 제공자의 거절 코드. 누가 재시도를
     *                              촉발할지(복구 서비스인가 판매자의 계좌 재연결인가)를 이 코드로 가른다.
     *                              그 밖에는 {@code null}
     */
    record TransferResult(ProviderOutcome outcome, String providerTransactionId, String failureCode) {

        public static TransferResult succeeded(String providerTransactionId) {
            return new TransferResult(ProviderOutcome.SUCCEEDED, providerTransactionId, null);
        }

        /** 이체를 <b>실행하기 전에</b> 거절됐다고 믿을 수 있을 때만 쓴다. 아니면 {@link #unknown()}이다. */
        public static TransferResult failed(String failureCode) {
            return new TransferResult(ProviderOutcome.FAILED, null, failureCode);
        }

        public static TransferResult unknown() {
            return new TransferResult(ProviderOutcome.UNKNOWN, null, null);
        }
    }
}
