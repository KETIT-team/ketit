package com.getit.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * 솔라피 발송기. 계약의 정본은 docs/integrations/solapi-sms-contract.md다.
 *
 * <p>네트워크를 타지 않는다 — 나가는 요청의 <b>모양</b>과 <b>실패가 던진다는 것</b>을 확인한다.
 * 실패를 삼킬지는 호출자(거래 알림 채널)가 정한다. 실제 발송은 키가 있는 환경에서만
 * 일어나고 그건 이 테스트의 범위가 아니다.
 */
class SolapiSmsSenderTest {

    private static final String API_KEY = "NCSTEST0000000000";
    private static final String API_SECRET = "SECRET00000000000000000000000000";
    private static final String SENDER = "01000000000";
    private static final Pattern AUTH = Pattern.compile(
            "HMAC-SHA256 apiKey=(?<key>[^,]+), date=(?<date>[^,]+), "
                    + "salt=(?<salt>[^,]+), signature=(?<signature>[0-9a-f]{64})");

    private RestClient.Builder builder;
    private MockRestServiceServer server;
    private SmsSender sender;

    @BeforeEach
    void setUp() {
        builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        sender = new SolapiSmsSender(
                new SolapiProperties(API_KEY, API_SECRET, SENDER, "https://api.solapi.test"),
                builder);
    }

    @Test
    @DisplayName("문서가 정한 경로·헤더·본문으로 한 번 보낸다")
    void sendsOneRequestInTheDocumentedShape() {
        server.expect(requestTo("https://api.solapi.test/messages/v4/send"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Content-Type", MediaType.APPLICATION_JSON_VALUE))
                .andExpect(jsonPath("$.message.to").value("01012345678"))
                .andExpect(jsonPath("$.message.from").value(SENDER))
                .andExpect(jsonPath("$.message.text").value("[GETIT] 인증번호 090924"))
                .andRespond(withSuccess("""
                        {"groupId":"G4V2","messageId":"M1","statusCode":"2000",
                         "statusMessage":"정상 접수(이통사로 접수 예정)"}
                        """, MediaType.APPLICATION_JSON));

        sender.send("01012345678", "[GETIT] 인증번호 090924", "key-1");

        server.verify();
    }

    @Test
    @DisplayName("Authorization은 apiKey·date·salt·signature 네 조각이고 서명은 date+salt의 HMAC이다")
    void authorizationHeaderFollowsTheApiKeyScheme() {
        server.expect(requestTo("https://api.solapi.test/messages/v4/send"))
                .andExpect(request -> {
                    String value = request.getHeaders().getFirst("Authorization");
                    Matcher matcher = AUTH.matcher(value == null ? "" : value);
                    assertThat(matcher.matches())
                            .as("Authorization 형식: %s", value).isTrue();
                    assertThat(matcher.group("key")).isEqualTo(API_KEY);
                    // 서명은 date + salt를 apiSecret으로 HMAC-SHA256한 hex다.
                    assertThat(matcher.group("signature")).isEqualTo(
                            hmacHex(matcher.group("date") + matcher.group("salt")));
                    // 시각은 ISO-8601이어야 한다 — 제공자가 오차를 검사한다.
                    assertThat(Instant.parse(matcher.group("date"))).isNotNull();
                })
                .andRespond(withSuccess("{\"statusCode\":\"2000\"}", MediaType.APPLICATION_JSON));

        sender.send("01012345678", "본문", "key-1");

        server.verify();
    }

    @Test
    @DisplayName("제공자 호출이 실패하면 던진다 — 삼킬지는 호출자가 정한다")
    void providerFailurePropagates() {
        server.expect(requestTo("https://api.solapi.test/messages/v4/send"))
                .andRespond(withServerError());

        assertThatThrownBy(() -> sender.send("01012345678", "본문", "key-1"))
                .isInstanceOf(RuntimeException.class);

        server.verify();
    }

    @Test
    @DisplayName("발송 키를 message.customFields.deliveryKey로 싣는다")
    void sendsCustomFieldsDeliveryKey() {
        server.expect(requestTo("https://api.solapi.test/messages/v4/send"))
                .andExpect(jsonPath("$.message.customFields.deliveryKey").value("key-1"))
                .andRespond(withSuccess("{\"statusCode\":\"2000\",\"messageId\":\"M1\"}",
                        MediaType.APPLICATION_JSON));

        sender.send("01012345678", "본문", "key-1");

        server.verify();
    }

    @Test
    @DisplayName("2000은 접수이고 messageId를 돌려준다")
    void classifiesAccepted() {
        server.expect(requestTo("https://api.solapi.test/messages/v4/send"))
                .andRespond(withSuccess("{\"statusCode\":\"2000\",\"messageId\":\"M1\"}",
                        MediaType.APPLICATION_JSON));

        assertThat(sender.send("01012345678", "본문", "key-1"))
                .isEqualTo(new SmsSendResult.Accepted("M1"));
    }

    @Test
    @DisplayName("1069는 속도 제한이다")
    void classifiesRateLimited() {
        server.expect(requestTo("https://api.solapi.test/messages/v4/send"))
                .andRespond(withSuccess("{\"statusCode\":\"1069\",\"statusMessage\":\"제한\"}",
                        MediaType.APPLICATION_JSON));

        assertThat(sender.send("01012345678", "본문", "key-1"))
                .isInstanceOf(SmsSendResult.RateLimited.class);
    }

    @Test
    @DisplayName("그 밖의 statusCode는 확정 거절이다")
    void classifiesOtherStatusAsRejected() {
        server.expect(requestTo("https://api.solapi.test/messages/v4/send"))
                .andRespond(withSuccess("""
                        {"statusCode":"3059","statusMessage":"등록되지 않은 발신번호입니다"}
                        """, MediaType.APPLICATION_JSON));

        assertThat(sender.send("01012345678", "본문", "key-1"))
                .isEqualTo(new SmsSendResult.Rejected("3059", "등록되지 않은 발신번호입니다"));
    }

    @Test
    @DisplayName("HTTP 503이면 던진다 — 접수 여부를 모른다")
    void throwsOnServerError() {
        server.expect(requestTo("https://api.solapi.test/messages/v4/send"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> sender.send("01012345678", "본문", "key-1"))
                .isInstanceOf(RuntimeException.class);
    }

    private static final String LIST_BODY = """
            {"limit":20,"messageList":{
              "M1":{"messageId":"M1","to":"01012345678","statusCode":"2000","customFields":{"deliveryKey":"other"}},
              "M2":{"messageId":"M2","to":"01012345678","statusCode":"2000","customFields":{"deliveryKey":"key-1"}}}}
            """;

    @Test
    @DisplayName("목록 조회에서 customFields.deliveryKey가 같은 메시지의 messageId를 돌려준다")
    void findAcceptedMatchesCustomField() {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(
                        "https://api.solapi.test/messages/v4/list?")))
                .andExpect(method(HttpMethod.GET))
                .andExpect(queryParam("to", "01012345678"))
                .andExpect(queryParam("startDate", "2026-12-05T07:21:10Z"))
                .andExpect(queryParam("limit", "100"))
                .andExpect(header("Authorization", org.hamcrest.Matchers.startsWith("HMAC-SHA256 ")))
                .andRespond(withSuccess(LIST_BODY, MediaType.APPLICATION_JSON));

        assertThat(sender.findAccepted("01012345678",
                Instant.parse("2026-12-05T07:21:10Z"), "key-1")).contains("M2");

        server.verify();
    }

    @Test
    @DisplayName("배열 모양의 messageList도 읽는다")
    void findAcceptedReadsArrayShape() {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(
                        "https://api.solapi.test/messages/v4/list?")))
                .andRespond(withSuccess("""
                        {"messageList":[{"messageId":"M9","statusCode":"4000","customFields":{"deliveryKey":"key-1"}}]}
                        """, MediaType.APPLICATION_JSON));

        assertThat(sender.findAccepted("01012345678", Instant.now(), "key-1")).contains("M9");
    }

    @Test
    @DisplayName("일치하는 메시지가 없으면 비어 있다")
    void findAcceptedEmptyWhenNoMatch() {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(
                        "https://api.solapi.test/messages/v4/list?")))
                .andRespond(withSuccess(LIST_BODY, MediaType.APPLICATION_JSON));

        assertThat(sender.findAccepted("01012345678", Instant.now(), "nope")).isEmpty();
    }

    @Test
    @DisplayName("키가 같아도 1069 등 거절 상태면 접수로 보지 않는다")
    void findAcceptedIgnoresRefusedStatus() {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(
                        "https://api.solapi.test/messages/v4/list?")))
                .andRespond(withSuccess("""
                        {"messageList":{"M5":{"messageId":"M5","statusCode":"1069",
                          "customFields":{"deliveryKey":"key-1"}},
                          "M6":{"messageId":"M6","customFields":{"deliveryKey":"key-1"}}}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(sender.findAccepted("01012345678", Instant.now(), "key-1")).isEmpty();
    }

    @Test
    @DisplayName("상태가 수신 완료(4000)면 접수로 본다")
    void findAcceptedAcceptsDeliveredStatus() {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(
                        "https://api.solapi.test/messages/v4/list?")))
                .andRespond(withSuccess("""
                        {"messageList":{"M7":{"messageId":"M7","statusCode":"4000",
                          "customFields":{"deliveryKey":"key-1"}}}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(sender.findAccepted("01012345678", Instant.now(), "key-1")).contains("M7");
    }

    private static String hmacHex(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(API_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
