package com.getit.finance.ssafy;

import com.getit.common.time.Kst;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * SSAFY 금융망 호출의 공통부 — 헤더 조립과 응답 판정. 계약은
 * docs/integrations/ssafy-card-payment-contract.md다.
 *
 * <p>게이트웨이 둘({@link SsafyAccountAuthGateway}·{@link SsafyBankTransferGateway})이 이것을
 * 공유한다. 두 게이트웨이를 나눠 둔 이유는 마커 규율이 달라서지만, 헤더 형식과 응답코드 판정은
 * 완전히 같아서 한 곳에 둔다.
 *
 * <h2>이 클래스는 트랜잭션도 마커도 모른다</h2>
 * 순수 호출자다. {@code financial_operation}을 언제 커밋하는지는 호출 도메인이 정한다
 * (trade-api.md §1.7 (2)).
 *
 * <h2>판정 규칙</h2>
 * <ul>
 *   <li>2xx + {@code Header.responseCode == H0000} → {@code SUCCEEDED}</li>
 *   <li>4xx, 또는 2xx인데 {@code H0000}이 아님 → {@code FAILED}(제공자의 명확한 거절)</li>
 *   <li>5xx·타임아웃·연결 실패·본문 파싱 실패 → {@code UNKNOWN}</li>
 * </ul>
 *
 * <p><b>기본값이 {@code UNKNOWN}이고 {@code FAILED}가 아니다.</b> 이체를 실제로는 보냈는데
 * {@code FAILED}로 적으면 재이체가 열려 두 번 나간다. 반대는 거래 내역 조회로 정확히 확정된다.
 */
class SsafyFinanceClient {

    private static final Logger log = LoggerFactory.getLogger(SsafyFinanceClient.class);

    /** 정상 응답코드. 이 값이 아니면 성공이 아니다. */
    static final String SUCCESS_CODE = "H0000";

    /** 이미 존재하는 사용자 ID. 계정 생성이 이 코드로 거절되면 조회로 회수한다. */
    static final String ALREADY_EXISTS_CODE = "E4002";

    private static final String INSTITUTION_CODE = "00100";
    private static final String FINTECH_APP_NO = "001";

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HHmmss");

    private static final ParameterizedTypeReference<Map<String, Object>> RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private static final SecureRandom RANDOM = new SecureRandom();

    private final RestClient restClient;
    private final String apiKey;

    SsafyFinanceClient(RestClient restClient, String apiKey) {
        this.restClient = restClient;
        this.apiKey = apiKey;
    }

    /**
     * 기관거래고유번호를 채번한다. 20자리 = {@code yyyyMMddHHmmss} + 난수 6자리.
     *
     * <p><b>요청마다 새 값이어야 한다.</b> 같은 값을 재사용하면 제공자가 {@code H1007}로
     * 거절한다 — 토스의 {@code Idempotency-Key}와 정반대 규율이다.
     *
     * <p>마커가 붙는 호출은 이 값을 마커가 채번해 커밋한 것을 그대로 받아 쓴다. 이 메서드는
     * 마커가 없는 조회·등록용이다.
     */
    static String newInstitutionTxId() {
        return LocalDateTime.now(Kst.ZONE).format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + String.format("%06d", RANDOM.nextInt(1_000_000));
    }

    /**
     * 공통 {@code Header}를 요구하는 {@code /edu/} API를 부른다.
     *
     * @param userKey 사용자 귀속 API의 사용자 키. 1원 인증은 판매자 키, 정산은 플랫폼 키다
     */
    SsafyResponse callEdu(
            String apiName, String path, String userKey, String institutionTxId,
            Map<String, Object> body) {

        Map<String, Object> request = new LinkedHashMap<>(body);
        request.put("Header", header(apiName, userKey, institutionTxId));
        return post(apiName, path, request, true);
    }

    /**
     * 공통 {@code Header}를 받지 않는 계정 API({@code /member}, {@code /member/search})를 부른다.
     *
     * <p>{@code apiKey}와 {@code userId}만 받고 {@code /edu/} 접두사도 없다. 그래서 경로가
     * 갈린다(계약 문서 §검증 대상 API 6·7).
     */
    SsafyResponse callMember(String apiName, String path, String userId) {
        return post(apiName, path, Map.of("apiKey", apiKey, "userId", userId), false);
    }

    private Map<String, Object> header(String apiName, String userKey, String institutionTxId) {
        LocalDateTime now = LocalDateTime.now(Kst.ZONE);
        Map<String, Object> header = new HashMap<>();
        header.put("apiName", apiName);
        header.put("apiServiceCode", apiName);
        header.put("transmissionDate", now.format(DATE));
        header.put("transmissionTime", now.format(TIME));
        header.put("institutionCode", INSTITUTION_CODE);
        header.put("fintechAppNo", FINTECH_APP_NO);
        header.put("institutionTransactionUniqueNo", institutionTxId);
        header.put("apiKey", apiKey);
        if (userKey != null) {
            header.put("userKey", userKey);
        }
        return header;
    }

    /** @param codeRequired 성공 응답에 결과 코드가 있어야 하는 API면 {@code true}. 계정 API만 코드가 없다 */
    private SsafyResponse post(String apiName, String path, Map<String, Object> request, boolean codeRequired) {
        try {
            return restClient.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .exchange((req, response) -> classify(apiName, response, codeRequired));
        } catch (RuntimeException e) {
            // 연결 실패·타임아웃. 도달했는지 알 수 없으므로 UNKNOWN이다.
            log.warn("SSAFY {} 호출 실패: {}", apiName, e.toString());
            return SsafyResponse.unknown();
        }
    }

    private SsafyResponse classify(
            String apiName, RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response,
            boolean codeRequired) throws IOException {

        HttpStatusCode status = response.getStatusCode();
        if (!status.is2xxSuccessful() && !status.is4xxClientError()) {
            // 5xx. 이체가 실제로 실행됐을 수 있다.
            log.warn("SSAFY {} 판별 불가. status={}", apiName, status.value());
            return SsafyResponse.unknown();
        }

        Map<String, Object> body = response.bodyTo(RESPONSE_TYPE);
        if (body == null) {
            // 본문을 못 읽으면 결과를 모른다. 2xx라도 성공으로 치지 않는다.
            log.warn("SSAFY {} 응답 본문을 읽지 못했다. status={}", apiName, status.value());
            return SsafyResponse.unknown();
        }

        String responseCode = responseCodeOf(body);
        if (status.is2xxSuccessful() && SUCCESS_CODE.equals(responseCode)) {
            return SsafyResponse.succeeded(responseCode, recOf(body));
        }
        if (status.is2xxSuccessful() && responseCode == null) {
            if (codeRequired) {
                // 이체가 나갔는지 알 수 없다. 성공으로 적으면 보내지 않은 돈이 보낸 것으로 남고 되돌릴 길이 없다.
                log.warn("SSAFY {} 성공 응답에 결과 코드가 없다. 판별하지 못한 것으로 본다.", apiName);
                return SsafyResponse.unknown();
            }
            // 계정 API는 Header가 없어 성공 응답에 responseCode도 없다. 2xx면 성공이다.
            return SsafyResponse.succeeded(SUCCESS_CODE, body);
        }
        log.info("SSAFY {} 거절. status={}, responseCode={}", apiName, status.value(), responseCode);
        return SsafyResponse.failed(responseCode);
    }

    /** 응답코드는 {@code Header} 안에 있고, 계정 API 오류만 최상위에 있다. */
    @SuppressWarnings("unchecked")
    private static String responseCodeOf(Map<String, Object> body) {
        if (body.get("Header") instanceof Map<?, ?> header) {
            Object code = ((Map<String, Object>) header).get("responseCode");
            if (code != null) {
                return String.valueOf(code);
            }
        }
        Object code = body.get("responseCode");
        return code == null ? null : String.valueOf(code);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> recOf(Map<String, Object> body) {
        if (body.get("REC") instanceof Map<?, ?> rec) {
            return (Map<String, Object>) rec;
        }
        // 이체는 REC가 출금·입금 두 레그의 배열이다. 배열은 호출자가 직접 다룬다.
        return body.get("REC") == null ? Map.of() : Map.of("REC", body.get("REC"));
    }
}
