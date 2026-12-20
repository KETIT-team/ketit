package com.getit.finance.ssafy;

import com.getit.common.time.Kst;
import com.getit.contract.BankTransferGateway;
import com.getit.contract.ProviderOutcome;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 판매자 정산 이체와 그 대사 조회. 계약은 docs/integrations/ssafy-card-payment-contract.md,
 * 호출자는 {@code com.getit.settlement.SettlementExecutor}다.
 *
 * <p>출금 계좌와 Header {@code userKey}는 <b>플랫폼</b> 것이다. 판매자 키를 쓰는
 * {@link SsafyAccountAuthGateway}와 갈리는 지점이다.
 *
 * <h2>응답을 잃으면 재이체하지 않는다</h2>
 * 유일한 복구 수단이 {@link #lookupHistory}다. 이체 요청의 요약 텍스트에
 * {@code settlement.provider_request_id}를 실어 두었기 때문에, 플랫폼 계좌의 거래 내역에서
 * 원거래를 결정적으로 찾을 수 있다.
 */
class SsafyBankTransferGateway implements BankTransferGateway {

    private static final Logger log = LoggerFactory.getLogger(SsafyBankTransferGateway.class);

    private static final String TRANSFER_PATH =
            "/edu/demandDeposit/updateDemandDepositAccountTransfer";
    private static final String HISTORY_PATH =
            "/edu/demandDeposit/inquireTransactionHistoryList";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    /**
     * 대사 조회 기간. 정산은 공연 시작 +24시간에 집어 가고 대사는 그 직후에 돌아서 하루면
     * 충분하지만, 재기동이 늦어진 경우까지 덮도록 7일을 본다.
     */
    private static final int LOOKUP_DAYS = 7;

    /**
     * 이체를 <b>실행하기 전에</b> 거절했다고 믿을 수 있는 코드. 이것만 {@code FAILED}다.
     *
     * <p>헤더 검증(H1000~H1010)과 본문 형식(Q1001), 이체 API가 명세한 업무 거절(계좌번호 A1003,
     * 거래금액 A1011, 잔액 부족 A1014, 1회·1일 한도 A1016·A1017, 요약 길이 A1018)이다
     * (ssafy-api-details.md). <b>H1007(기관거래고유번호 중복)은 뺀다</b> — 같은 번호가 이미 접수됐다는
     * 뜻이라 원거래가 나갔을 수 있다. Q1000("기타")과 명세에 없는 코드도 뺀다.
     *
     * <p>여기서 빠진 거절은 {@code UNKNOWN}으로 돌려 거래 내역 조회로 판별한다. 실행된 이체를
     * {@code FAILED}로 적으면 재시도가 새 이체를 보내 두 번 나가고, 반대로 실행 안 된 이체를
     * {@code UNKNOWN}으로 적는 비용은 조회 한 번과 사람의 확인이다.
     */
    private static final Set<String> PRE_EXECUTION_REJECTIONS = Set.of(
            "H1000", "H1001", "H1002", "H1003", "H1004", "H1005", "H1006", "H1008", "H1009", "H1010",
            "Q1001",
            "A1003", "A1011", "A1014", "A1016", "A1017", "A1018");

    private final SsafyFinanceClient client;
    private final String platformUserKey;
    private final String platformAccountNo;

    SsafyBankTransferGateway(
            SsafyFinanceClient client, String platformUserKey, String platformAccountNo) {
        this.client = client;
        this.platformUserKey = platformUserKey;
        this.platformAccountNo = platformAccountNo;
    }

    /**
     * 플랫폼 계좌 → 판매자 계좌 1회 이체.
     *
     * <p>{@code bankCode}는 요청에 싣지 않는다 — 제공자 이체 API가 계좌번호만으로 대상을
     * 지정한다. 인터페이스에 남아 있는 이유는 거래 내역 대사에서 계좌를 특정할 때 쓰이기
     * 때문이다.
     *
     * <p>{@code institutionTxId}를 여기서 채번하지 않는다. 마커가 커밋한 값을 그대로 쓴다.
     */
    @Override
    public TransferResult transfer(
            String institutionTxId, String bankCode, String accountNo, int amount, String summary) {

        SsafyResponse response = client.callEdu(
                "updateDemandDepositAccountTransfer", TRANSFER_PATH, platformUserKey,
                institutionTxId,
                Map.of(
                        "withdrawalAccountNo", platformAccountNo,
                        "depositAccountNo", accountNo,
                        // 금액은 문자열이다. 숫자로 보내면 제공자가 Q1001(본문 형식 오류)로
                        // 거절한다 — 배포본 명세는 Long이라고 적고 있지만 실제 API는 다르다
                        // (2026-09-08 직접 호출로 확인, ssafy-api-details.md §0.3).
                        "transactionBalance", String.valueOf(amount),
                        "withdrawalTransactionSummary", summary,
                        "depositTransactionSummary", summary));

        return switch (response.outcome()) {
            case SUCCEEDED -> TransferResult.succeeded(withdrawalTransactionNo(response));
            case FAILED -> {
                if (PRE_EXECUTION_REJECTIONS.contains(response.responseCode())) {
                    yield TransferResult.failed(response.responseCode());
                }
                log.warn("정산 이체 거절 코드를 실행 전 거절로 믿을 수 없다. 조회로 판별한다. code={}",
                        response.responseCode());
                yield TransferResult.unknown();
            }
            case UNKNOWN -> TransferResult.unknown();
        };
    }

    /**
     * 플랫폼 계좌의 출금 내역에서 요약 텍스트로 원거래를 찾는다.
     *
     * <p><b>판매자 계좌가 아니라 플랫폼 계좌를 조회한다.</b> 조회할 수 있는 것은 우리 계좌의
     * 내역이고, 판매자 계좌는 상대 계좌({@code transactionAccountNo})로 대조한다.
     *
     * <p><b>내역에 없다고 이체가 안 나갔다고 단정하지 않는다.</b> 조회 기간 밖에 있거나 아직 내역에
     * 오르지 않았을 수 있다. 실패로 적으면 "보내지 않았다"가 사실로 굳어 다시 보내게 되고, 실제로는
     * 나간 돈이면 두 번 지급한다. 찾았을 때만 성공이고 나머지는 전부 {@code UNKNOWN}이며, 호출자가
     * {@code REVIEW_REQUIRED}로 올린다.
     */
    @Override
    public TransferResult lookupHistory(String bankCode, String accountNo, String summaryMarker) {
        LocalDate today = LocalDate.now(Kst.ZONE);
        SsafyResponse response = client.callEdu(
                "inquireTransactionHistoryList", HISTORY_PATH, platformUserKey,
                SsafyFinanceClient.newInstitutionTxId(),
                Map.of(
                        "accountNo", platformAccountNo,
                        "startDate", today.minusDays(LOOKUP_DAYS).format(DATE),
                        "endDate", today.format(DATE),
                        "transactionType", "D",
                        "orderByType", "DESC"));

        if (response.outcome() != ProviderOutcome.SUCCEEDED) {
            log.warn("정산 대사 조회가 판별에 실패했다. outcome={}, responseCode={}",
                    response.outcome(), response.responseCode());
            return TransferResult.unknown();
        }

        for (Map<String, Object> row : historyRows(response)) {
            if (summaryMarker.equals(stringOf(row, "transactionSummary"))
                    && accountNo.equals(stringOf(row, "transactionAccountNo"))) {
                return TransferResult.succeeded(stringOf(row, "transactionUniqueNo"));
            }
        }
        log.warn("최근 {}일 거래 내역에서 원거래를 찾지 못했다. 실패로 단정하지 않는다.", LOOKUP_DAYS);
        return TransferResult.unknown();
    }

    /**
     * 이체 응답 {@code REC}는 출금·입금 두 레그다. 우리 계좌에서 빠진 쪽(출금,
     * {@code transactionType = 2})의 거래고유번호를 저장한다 — 대사 때 조회하는 것이
     * 플랫폼 계좌 내역이기 때문이다.
     */
    private static String withdrawalTransactionNo(SsafyResponse response) {
        List<Map<String, Object>> legs = recList(response.rec().get("REC"));
        for (Map<String, Object> leg : legs) {
            if ("2".equals(stringOf(leg, "transactionType"))) {
                return stringOf(leg, "transactionUniqueNo");
            }
        }
        return legs.isEmpty() ? null : stringOf(legs.get(0), "transactionUniqueNo");
    }

    private static List<Map<String, Object>> historyRows(SsafyResponse response) {
        Object rec = response.rec().get("list") != null
                ? response.rec().get("list")
                : response.rec().get("REC");
        if (rec instanceof Map<?, ?> map) {
            return recList(map.get("list"));
        }
        return recList(rec);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> recList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream()
                    .filter(Map.class::isInstance)
                    .map(item -> (Map<String, Object>) item)
                    .toList();
        }
        return List.of();
    }

    private static String stringOf(Map<String, Object> row, String field) {
        Object value = row.get(field);
        return value == null ? null : String.valueOf(value);
    }
}
