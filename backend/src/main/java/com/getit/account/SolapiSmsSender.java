package com.getit.account;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * 솔라피로 SMS 한 통을 보낸다. 제공자 계약의 정본은
 * docs/integrations/solapi-sms-contract.md다.
 *
 * <p><b>응답을 받은 결과는 {@link SmsSendResult}로 나눈다</b> — 접수(2000), 속도 제한(1069),
 * 확정 거절(그 밖). <b>응답을 받지 못한 HTTP 수준 실패(연결·시간초과·5xx)는
 * {@link RuntimeException}</b>이며 접수 여부를 모르는 상태다. 솔라피에는 멱등키가 없어서
 * 발송 키를 {@code customFields}에 싣고 {@link #findAccepted}로 되묻는다.
 *
 * <p><b>4xx도 지금은 {@link RuntimeException}이다</b> — {@code retrieve()}의 기본 상태 처리가 본문을
 * 읽기 전에 던진다. 그래서 소비자는 4xx를 전송 실패로 보고 5회까지 재시도한다(매번 조회 먼저).
 * 솔라피가 미등록 발신번호·잔액 부족을 4xx로 주는지 200 + statusCode로 주는지는 배포 전 실호출에서
 * 확인한 뒤 분기를 정한다(solapi-sms-contract.md "배포 전 실호출에서 확인할 것").
 *
 * <p>{@code @Primary}인 이유는 대체 발송기와의 경쟁 때문이다.
 * {@code @ConditionalOnMissingBean}은 자동설정 클래스에서만 평가 순서가 보장되므로, 실제
 * 구현 쪽에서 우선순위를 명시해 두 빈이 함께 남는 상황을 없앤다.
 *
 * <p>키가 설정되지 않은 환경(로컬·테스트)에서는 이 빈이 만들어지지 않는다 —
 * {@link SolapiSmsSenderConfig}가 그 판정을 한다.
 */
public class SolapiSmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(SolapiSmsSender.class);
    private static final String SEND_PATH = "/messages/v4/send";
    private static final String LIST_PATH = "/messages/v4/list";
    /** 목록 조회 한 쪽의 건수. 최대값을 확인하지 못해 정한 값이며 쪽 넘김은 하지 않는다. */
    private static final int LIST_LIMIT = 100;
    private static final String DELIVERY_KEY_FIELD = "deliveryKey";

    /** 접수 성공. 이통사 전달 결과는 이 응답이 말하지 않는다. */
    private static final String ACCEPTED = "2000";

    /**
     * 조회에서 "접수된 메시지"로 인정하는 statusCode: 접수(2000)·이통사 접수(3000)·수신 완료(4000).
     * 가정이다 — 배포 전 실호출에서 확인한다(solapi-sms-contract.md). 그 밖의 값(1069 등 거절)은
     * 일치하는 키가 있어도 접수가 아니므로 호출자가 다시 보낸다.
     */
    private static final Set<String> ACCEPTED_STATUS = Set.of("2000", "3000", "4000");

    /** 계정에 설정된 발송 속도 제한. 시간이 지나면 풀리므로 거절과 구분한다. */
    private static final String RATE_LIMITED = "1069";

    private static final ParameterizedTypeReference<Map<String, Object>> RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final SolapiProperties properties;
    private final RestClient restClient;
    private final SolapiSignature signature = new SolapiSignature();

    public SolapiSmsSender(SolapiProperties properties, RestClient.Builder restClientBuilder) {
        this.properties = properties;
        this.restClient = restClientBuilder.baseUrl(properties.baseUrl()).build();
    }

    @Override
    public SmsSendResult send(String phoneNumber, String text, String deliveryKey) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("to", phoneNumber);
        message.put("from", properties.sender());
        message.put("text", text);
        if (deliveryKey != null) {
            // 솔라피에는 멱등키가 없다. 이 값이 발송 뒤 접수 여부를 조회하는 유일한 열쇠다.
            message.put("customFields", Map.of(DELIVERY_KEY_FIELD, deliveryKey));
        }

        Map<String, Object> response = restClient.post()
                .uri(SEND_PATH)
                .header("Authorization", authorization())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("message", message))
                .retrieve()
                .body(RESPONSE_TYPE);

        String statusCode = response == null || response.get("statusCode") == null
                ? null : String.valueOf(response.get("statusCode"));
        if (ACCEPTED.equals(statusCode)) {
            return new SmsSendResult.Accepted(String.valueOf(response.get("messageId")));
        }
        String statusMessage = response == null || response.get("statusMessage") == null
                ? null : String.valueOf(response.get("statusMessage"));
        // 본문·번호를 로그에 남기지 않는다 — 인증코드와 거래 내용이 그 안에 있다.
        log.warn("솔라피가 접수하지 않았다. statusCode={}, statusMessage={}", statusCode, statusMessage);
        if (RATE_LIMITED.equals(statusCode)) {
            return new SmsSendResult.RateLimited();
        }
        return new SmsSendResult.Rejected(statusCode, statusMessage);
    }

    @Override
    public Optional<String> findAccepted(String phoneNumber, Instant since, String deliveryKey) {
        // 초 단위 ISO 8601 UTC. Instant.toString의 소수 초는 제공자가 받는 형식이 아닐 수 있다.
        String startDate = since.truncatedTo(ChronoUnit.SECONDS).toString();
        Map<String, Object> response = restClient.get()
                .uri(uri -> uri.path(LIST_PATH)
                        .queryParam("to", phoneNumber)
                        .queryParam("startDate", startDate)
                        .queryParam("limit", LIST_LIMIT)
                        .build())
                .header("Authorization", authorization())
                .retrieve()
                .body(RESPONSE_TYPE);

        Object list = response == null ? null : response.get("messageList");
        // 계약 문서에 모양이 기록돼 있지 않다 — messageId를 키로 한 객체와 배열을 모두 읽는다.
        Collection<?> messages = list instanceof Map<?, ?> map ? map.values()
                : list instanceof Collection<?> collection ? collection : List.of();
        for (Object item : messages) {
            if (item instanceof Map<?, ?> message
                    && message.get("customFields") instanceof Map<?, ?> fields
                    && deliveryKey.equals(fields.get(DELIVERY_KEY_FIELD))
                    && message.get("messageId") != null
                    && message.get("statusCode") != null
                    && ACCEPTED_STATUS.contains(String.valueOf(message.get("statusCode")))) {
                return Optional.of(String.valueOf(message.get("messageId")));
            }
        }
        return Optional.empty();
    }

    private String authorization() {
        return signature.authorizationHeader(
                properties.apiKey(), properties.apiSecret(), Instant.now());
    }
}
