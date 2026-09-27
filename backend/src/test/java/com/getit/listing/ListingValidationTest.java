package com.getit.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 등록 요청의 값 검증. 정본은 listing-api.md §3의 "검증 순서"와 오류 표다.
 *
 * <p>티켓의 완료 조건 중 하나가 <b>좌석유형별 필수 필드 검증이 422로 걸리는 테스트</b>다.
 * 그 분기가 이 파일의 중심이고, 나머지 가격·연석·거래방식 규칙도 같은 형식으로 묶었다.
 *
 * <p>모든 거절 케이스에서 {@code listing} 행이 생기지 않는 것까지 확인한다 — 인수조건이
 * 반복해서 "422이고 미생성"이라고 적기 때문이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ListingValidationTest {

    private static final long SELLER = 53001;
    private static final long PARSED = 53001;
    private static final long UNPARSED = 53002;

    @Autowired private MockMvc mvc;
    @Autowired private JdbcClient jdbc;
    @Autowired private JwtTokenService tokens;

    private String token;

    /** 롤백 대신 지운다. 이유는 {@code ListingApiTest.cleanUp}과 같다(멱등 레코드가 따로 커밋된다). */
    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM idempotency_record WHERE owner_user_id = 53001").update();
        jdbc.sql("DELETE FROM listing_dutch WHERE listing_id IN (SELECT id FROM listing WHERE seller_id = 53001)").update();
        jdbc.sql("DELETE FROM listing WHERE seller_id = 53001").update();
        jdbc.sql("DELETE FROM performance_session WHERE performance_id IN (53001,53002)").update();
        jdbc.sql("DELETE FROM payment_method WHERE user_id = 53001").update();
        jdbc.sql("DELETE FROM linked_account WHERE user_id = 53001").update();
        jdbc.sql("DELETE FROM performance WHERE id IN (53001,53002)").update();
        jdbc.sql("DELETE FROM `user` WHERE id = 53001").update();
    }

    @BeforeEach
    void fixtures() {
        token = tokens.issueAccessToken(SELLER, Role.USER);
        jdbc.sql("""
                INSERT INTO `user` (id,email,password_hash,nickname,created_at,updated_at)
                VALUES (53001,'validator@example.test','x','검증판매자',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO linked_account (user_id,bank_code,account_no,holder_name,verified_at,created_at,updated_at)
                VALUES (53001,'088','1111111111','검증판매자',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO payment_method
                  (user_id,billing_key,issuer_code,masked_number,alias,status,created_at,updated_at)
                VALUES (53001,'billing-53001','SHINHAN','100576******8098','신한 자동결제','ACTIVE',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance
                  (id,kopis_id,title,venue_name,starts_on,ends_on,seat_grade_parsed,seat_grade_prices,created_at,updated_at)
                VALUES
                  (53001,'VALID53A','파싱성공','공연장','2026-09-01','2027-09-30',TRUE,
                   '{"VIP":132000}',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (53002,'VALID53B','파싱실패','공연장','2026-09-01','2027-09-30',FALSE,
                   '{}',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
    }

    /**
     * AC-LIST-REG-002·003, AC-LIST-SEAT-001: 좌석유형이 요구하지 않는 필드를 실으면 422다.
     *
     * <p>{@code row_no}와 {@code entry_no}를 별도 컬럼으로 나눈 결정이 여기서 계약으로 나타난다.
     */
    @Test
    void standingRejectsReservedOnlyFields() throws Exception {
        expectRejected(standingWith("\"floor\":1"), 422, "SEAT_FIELDS_NOT_ALLOWED");
        expectRejected(standingWith("\"rowNo\":\"12\""), 422, "SEAT_FIELDS_NOT_ALLOWED");
        expectRejected(standingWith("\"seatNumbers\":[5]"), 422, "SEAT_FIELDS_NOT_ALLOWED");
    }

    /** 지정석에 입장번호를 실으면 422다. */
    @Test
    void reservedRejectsEntryNumbers() throws Exception {
        expectRejected("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "entryNo":[11],"delivery":["PIN"],"type":"NORMAL","price":105000}
                """, 422, "SEAT_FIELDS_NOT_ALLOWED");
    }

    /** AC-LIST-REG-008: 매수·층·번호·정가 범위. 화면이 막아도 API 직접 호출은 서버가 막아야 한다. */
    @Test
    void registrationBoundsAreEnforced() throws Exception {
        String seats21 = java.util.stream.IntStream.rangeClosed(1, 21).mapToObj(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        expectRejectedField("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":21,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[%s],
                 "delivery":["PIN"],"type":"NORMAL","price":105000}
                """.formatted(seats21), "quantity");
        expectRejectedField("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":100,"rowNo":"12","seatNumbers":[5],
                 "delivery":["PIN"],"type":"NORMAL","price":105000}
                """, "floor");
        expectRejectedField("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[0],
                 "delivery":["PIN"],"type":"NORMAL","price":105000}
                """, "seatNumbers");
        expectRejectedField("""
                {"performanceId":53002,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"STANDING","seatGrade":"STANDING A","entryNo":[-3],
                 "delivery":["ONSITE"],"type":"NORMAL","price":50000,"faceValue":60000}
                """, "entryNo");
        expectRejectedField("""
                {"performanceId":53002,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"STANDING","seatGrade":"STANDING A","entryNo":[1],
                 "delivery":["ONSITE"],"type":"NORMAL","price":50000,"faceValue":100000001}
                """, "faceValue");
    }

    private void expectRejectedField(String body, String field) throws Exception {
        mvc.perform(request(body))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field));
        assertThat(countListings()).isZero();
    }

    /** AC-LIST-REG-002·003: 번호 배열 길이는 매수와 같아야 한다. */
    @Test
    void seatAndEntryNumberCountsMustMatchQuantity() throws Exception {
        expectRejected("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":3,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5,7],
                 "delivery":["PIN"],"type":"NORMAL","price":105000}
                """, 422, "SEAT_NUMBERS_COUNT_MISMATCH");

        expectRejected("""
                {"performanceId":53002,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":2,
                 "seatType":"STANDING","seatGrade":"STANDING A","entryNo":[11,12,13],
                 "delivery":["ONSITE"],"type":"NORMAL","price":50000,"faceValue":60000}
                """, 422, "ENTRY_NUMBERS_COUNT_MISMATCH");
    }

    /**
     * AC-LIST-SEAT-003: 좌석번호 중복은 422지만 <b>비연속은 허용</b>한다.
     *
     * <p>홀짝 번호 체계가 있는 공연장에서 나란히 붙은 좌석이 5·7일 수 있어 연속성을 강제하면
     * 실제 연석이 거절된다. 플랫폼은 통로와 블록 경계를 모르므로 붙어 있음을 판정하지 않는다.
     */
    @Test
    void duplicateSeatNumbersRejectedButNonContiguousAllowed() throws Exception {
        expectRejected("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":2,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5,5],
                 "sellerAttestedAdjacent":true,"delivery":["PIN"],"type":"NORMAL","price":105000}
                """, 422, "SEAT_NUMBER_DUPLICATED");

        mvc.perform(request("""
                        {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":2,
                         "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5,7],
                         "sellerAttestedAdjacent":true,"delivery":["PIN"],"type":"NORMAL","price":105000}
                        """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sellerAttestedAdjacent").value(true));
    }

    /** AC-LIST-SEAT-002·004: 연석 보증은 지정석 2매 이상에서만 가능하다. */
    @Test
    void adjacencyRequiresReservedSeatWithTwoOrMore() throws Exception {
        expectRejected("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "sellerAttestedAdjacent":true,"delivery":["PIN"],"type":"NORMAL","price":105000}
                """, 422, "ADJACENCY_NOT_ALLOWED");

        expectRejected("""
                {"performanceId":53002,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":2,
                 "seatType":"STANDING","seatGrade":"STANDING A","entryNo":[11,12],
                 "sellerAttestedAdjacent":true,"delivery":["ONSITE"],"type":"NORMAL",
                 "price":50000,"faceValue":60000}
                """, 422, "ADJACENCY_NOT_ALLOWED");
    }

    /** AC-LIST-DELIV-001: 거래방식 0개는 422다. */
    @Test
    void emptyDeliveryRejected() throws Exception {
        expectRejected("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":[],"type":"NORMAL","price":105000}
                """, 422, "DELIVERY_METHOD_REQUIRED");
    }

    /** AC-PERF-PRICE-005: 파싱 실패 공연에서 정가를 빼면 422다. */
    @Test
    void faceValueRequiredOnUnparsedPerformance() throws Exception {
        expectRejected("""
                {"performanceId":53002,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"STANDING","seatGrade":"STANDING A","entryNo":[11],
                 "delivery":["ONSITE"],"type":"NORMAL","price":50000}
                """, 422, "FACE_VALUE_REQUIRED");
    }

    /** AC-PERF-PRICE-004: 파싱 성공 공연의 저장 목록에 없는 등급은 422다. */
    @Test
    void unknownSeatGradeOnParsedPerformanceRejected() throws Exception {
        expectRejected("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"없는등급","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":["PIN"],"type":"NORMAL","price":50000}
                """, 422, "VALIDATION_FAILED");
    }

    /** AC-LIST-PRICE-002·006: 정가 초과와 1,000원 눈금 위반. */
    @Test
    void priceCeilingAndUnitRules() throws Exception {
        expectRejected(normalPrice(140000), 422, "PRICE_EXCEEDS_FACE_VALUE");
        expectRejected(normalPrice(105500), 422, "PRICE_UNIT_INVALID");
        expectRejected(normalPrice(500), 422, "PRICE_UNIT_INVALID");

        mvc.perform(request(normalPrice(105000))).andExpect(status().isCreated());
    }

    /** AC-LIST-PRICE-003·006, AC-LIST-REG-006: 더치 파라미터 규칙. */
    @Test
    void dutchParameterRules() throws Exception {
        String seconds = dutch(100000, 60000, 10000, 10)
                .replace("\"stepIntervalMin\":10", "\"stepIntervalSec\":1");
        mvc.perform(request(seconds)).andExpect(status().isCreated());
        expectRejected(seconds.replace("\"stepIntervalSec\":1", "\"stepIntervalSec\":0"),
                422, "DUTCH_PARAMS_INVALID");
        // 시작가가 정가를 넘는다.
        expectRejected(dutch(140000, 60000, 10000, 10), 422, "PRICE_EXCEEDS_FACE_VALUE");
        // 최저가가 시작가보다 크다.
        expectRejected(dutch(100000, 120000, 10000, 10), 422, "DUTCH_PARAMS_INVALID");
        // 시작가가 1,000원 눈금을 벗어난다.
        expectRejected(dutch(100500, 60000, 10000, 10), 422, "PRICE_UNIT_INVALID");
        // 최저가가 1,000원 하한 아래다.
        expectRejected(dutch(100000, 500, 10000, 10), 422, "PRICE_UNIT_INVALID");
        // 간격이 0이다.
        expectRejected(dutch(100000, 60000, 10000, 0), 422, "DUTCH_PARAMS_INVALID");

        // 최저가는 정가와 비교하지 않는다 — 시작가만 막으면 이후 모든 시점이 정가 이하다.
        mvc.perform(request(dutch(130000, 20000, 10000, 10))).andExpect(status().isCreated());
    }

    /** 더치에 판매가를, 일반에 더치 조건을 실으면 각각 422다. */
    @Test
    void priceAndDutchFieldsAreMutuallyExclusive() throws Exception {
        expectRejected("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":["PIN"],"type":"DUTCH","price":100000,
                 "dutch":{"startPrice":100000,"floorPrice":60000,"stepAmount":10000,
                          "stepIntervalMin":10,"startedAt":"2027-09-01T15:00:00+09:00"}}
                """, 422, "VALIDATION_FAILED");

        expectRejected("""
                {"performanceId":53001,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":["PIN"],"type":"NORMAL","price":105000,
                 "dutch":{"startPrice":100000,"floorPrice":60000,"stepAmount":10000,
                          "stepIntervalMin":10,"startedAt":"2027-09-01T15:00:00+09:00"}}
                """, 422, "VALIDATION_FAILED");
    }

    /** 없는 공연은 404다. 소유 개념이 없는 공개 리소스이기 때문이다. */
    @Test
    void unknownPerformanceIsNotFound() throws Exception {
        expectRejected("""
                {"performanceId":999999,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":["PIN"],"type":"NORMAL","price":105000}
                """, 404, "PERFORMANCE_NOT_FOUND");
    }

    // ---- 헬퍼 -------------------------------------------------------------

    private void expectRejected(String body, int status, String code) throws Exception {
        mvc.perform(request(body))
                .andExpect(status().is(status))
                .andExpect(jsonPath("$.code").value(code));
        assertThat(countListings()).isZero();
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request(String body) {
        return post("/api/listings")
                .header("Idempotency-Key", java.util.UUID.randomUUID().toString())
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private Integer countListings() {
        return jdbc.sql("SELECT COUNT(*) FROM listing WHERE seller_id = 53001").query(Integer.class).single();
    }

    /** 스탠딩 등록 요청에 지정석 전용 필드 하나를 덧붙인다. */
    private static String standingWith(String extraField) {
        return """
                {"performanceId":%d,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"STANDING","seatGrade":"STANDING A","entryNo":[11],"delivery":["ONSITE"],
                 "type":"NORMAL","price":50000,"faceValue":60000,%s}
                """.formatted(UNPARSED, extraField);
    }

    private static String normalPrice(int price) {
        return """
                {"performanceId":%d,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":["PIN"],"type":"NORMAL","price":%d}
                """.formatted(PARSED, price);
    }

    private static String dutch(int startPrice, int floorPrice, int stepAmount, int stepIntervalMin) {
        return """
                {"performanceId":%d,"sessionStartsAt":"2027-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":["PIN"],"type":"DUTCH",
                 "dutch":{"startPrice":%d,"floorPrice":%d,"stepAmount":%d,"stepIntervalMin":%d,
                          "startedAt":"2027-09-01T15:00:00+09:00"}}
                """.formatted(PARSED, startPrice, floorPrice, stepAmount, stepIntervalMin);
    }
}
