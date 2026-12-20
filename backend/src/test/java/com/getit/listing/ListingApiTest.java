package com.getit.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import java.util.UUID;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code POST}·{@code GET}·{@code PATCH /api/listings}의 계약.
 *
 * <p>인수조건 {@code AC-LIST-REG-001~007·009}, {@code AC-LIST-SEAT-001~004},
 * {@code AC-LIST-PRICE-001~006}, {@code AC-LIST-STATE-002}, {@code AC-LIST-DELIV-001~002},
 * {@code AC-PERF-SESSION-003·005·007}, {@code AC-PERF-PRICE-004·005}를 덮는다.
 *
 * <p>실제 MySQL을 쓰는 이유는 JSON 컬럼({@code seat_numbers}·{@code entry_no}·{@code delivery})과
 * {@code ux_session_performance_starts}의 유일성이 이 티켓의 계약 자체이기 때문이다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ListingApiTest {

    private static final long SELLER = 52001;
    private static final long SELLER_NO_ACCOUNT = 52002;
    private static final long SELLER_NO_CARD = 52003;
    private static final long BUYER = 52004;

    /** 파싱 성공 공연. 등급 정가 VIP 132,000원이 저장돼 있다. */
    private static final long PARSED = 52001;
    /** 파싱 실패 공연. 판매자가 등급과 정가를 직접 입력한다. */
    private static final long UNPARSED = 52002;

    @Autowired private MockMvc mvc;
    @Autowired private JdbcClient jdbc;
    @Autowired private JwtTokenService tokens;
    @Autowired private ObjectMapper mapper;
    @Autowired private SellerEligibilityReader eligibility;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;

    private String sellerToken;
    private String buyerToken;

    /**
     * 트랜잭션 롤백 대신 지워서 되돌린다.
     *
     * <p>등록은 {@code Idempotency-Key}를 요구하고({@code LIST-REG-009}), 멱등 레코드는
     * {@code REQUIRES_NEW}로 따로 커밋되며 {@code owner_user_id}가 {@code user}를 FK로 가리킨다.
     * 테스트 트랜잭션으로 감싸면 첫 등록이 매칭 경로에서 판매자 행을 {@code FOR UPDATE}로 잡은 채
     * 끝나지 않아, 같은 테스트의 두 번째 등록이 그 FK 검사에서 잠금 대기로 멈춘다(실측: 50초 뒤
     * {@code Lock wait timeout}). 지금은 매물만 잠가 그 대기는 없지만, 운영처럼 요청마다 커밋하고 끝에 지운다.
     */
    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM idempotency_record WHERE owner_user_id IN (52001,52002,52003,52004)").update();
        jdbc.sql("DELETE FROM price_offer WHERE listing_id IN (SELECT id FROM listing WHERE seller_id IN (52001,52002,52003))").update();
        jdbc.sql("DELETE FROM notification_delivery WHERE user_id IN (52001,52002,52003,52004)").update();
        jdbc.sql("DELETE FROM notification WHERE user_id IN (52001,52002,52003,52004)").update();
        jdbc.sql("DELETE FROM listing_dutch WHERE listing_id IN (SELECT id FROM listing WHERE seller_id IN (52001,52002,52003))").update();
        jdbc.sql("DELETE FROM listing WHERE seller_id IN (52001,52002,52003)").update();
        jdbc.sql("DELETE FROM performance_session WHERE performance_id IN (52001,52002)").update();
        jdbc.sql("DELETE FROM payment_method WHERE user_id IN (52001,52002,52003,52004)").update();
        jdbc.sql("DELETE FROM linked_account WHERE user_id IN (52001,52002,52003,52004)").update();
        jdbc.sql("DELETE FROM performance WHERE id IN (52001,52002)").update();
        jdbc.sql("DELETE FROM `user` WHERE id IN (52001,52002,52003,52004)").update();
    }

    @BeforeEach
    void fixtures() {
        sellerToken = tokens.issueAccessToken(SELLER, Role.USER);
        buyerToken = tokens.issueAccessToken(BUYER, Role.USER);

        jdbc.sql("""
                INSERT INTO `user` (id,email,password_hash,nickname,review_score,created_at,updated_at) VALUES
                  (52001,'seller@example.test','x','판매자',4.60,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (52002,'noaccount@example.test','x','계좌없음',NULL,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (52003,'nocard@example.test','x','카드없음',NULL,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (52004,'buyer@example.test','x','구매자',NULL,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();

        // 판매자와 "카드없음"에게만 인증 계좌를 준다. 결제수단은 판매자에게만 준다.
        jdbc.sql("""
                INSERT INTO linked_account (user_id,bank_code,account_no,holder_name,verified_at,created_at,updated_at)
                VALUES (52001,'088','1111111111','판매자',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (52003,'088','3333333333','카드없음',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO payment_method
                  (user_id,billing_key,issuer_code,masked_number,alias,status,created_at,updated_at)
                VALUES (52001,'billing-52001','SHINHAN','100576******8098','신한 자동결제','ACTIVE',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();

        jdbc.sql("""
                INSERT INTO performance
                  (id,kopis_id,title,venue_name,starts_on,ends_on,seat_grade_parsed,seat_grade_prices,created_at,updated_at)
                VALUES
                  (52001,'LIST52A','파싱성공 공연','공연장','2026-09-01','2099-09-30',TRUE,
                   '{"VIP":132000,"R":99000}',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6)),
                  (52002,'LIST52B','파싱실패 공연','공연장','2026-09-01','2099-09-30',FALSE,
                   '{}',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
    }

    // ---- 등록 -------------------------------------------------------------

    /** AC-LIST-REG-001·002, AC-LIST-SEAT-003, AC-PERF-PRICE-004: 지정석 연석 등록. */
    @Test
    void registersReservedListingAndFillsFaceValueFromCatalog() throws Exception {
        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reservedBody(2, "[5,7]", 105000, true, 200000)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sellerId").value(SELLER))
                .andExpect(jsonPath("$.status").value("AVAILABLE"))
                .andExpect(jsonPath("$.version").value(0))
                // 파싱 성공 공연이라 요청의 200,000원은 무시하고 등급 정가를 쓴다.
                .andExpect(jsonPath("$.faceValue").value(132000))
                .andExpect(jsonPath("$.currentUnitPrice").value(105000))
                // 실제 비율 20.45%를 버려 20으로 낸다.
                .andExpect(jsonPath("$.discountRate").value(20))
                .andExpect(jsonPath("$.seatNumbers", hasSize(2)))
                .andExpect(jsonPath("$.entryNo").doesNotExist())
                .andExpect(jsonPath("$.sellerAttestedAdjacent").value(true))
                .andExpect(jsonPath("$.dutch").doesNotExist());
    }

    /** AC-LIST-REG-003, AC-LIST-SEAT-004: 스탠딩은 층·열이 NULL이고 연석 보증이 false다. */
    @Test
    void registersStandingListingWithoutFloorOrRow() throws Exception {
        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"performanceId":52002,"sessionStartsAt":"2099-09-12T19:30:00+09:00",
                                 "quantity":3,"seatType":"STANDING","seatGrade":"STANDING A",
                                 "entryNo":[11,12,13],"delivery":["ONSITE"],
                                 "type":"NORMAL","price":50000,"faceValue":60000}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.floor").doesNotExist())
                .andExpect(jsonPath("$.rowNo").doesNotExist())
                .andExpect(jsonPath("$.entryNo", hasSize(3)))
                .andExpect(jsonPath("$.sellerAttestedAdjacent").value(false))
                // 파싱 실패 공연이라 판매자 입력값이 그대로 저장된다.
                .andExpect(jsonPath("$.faceValue").value(60000));
    }

    /** AC-LIST-REG-004: 생략한 구역·설명은 NULL이며 대체 문자열이 들어가지 않는다. */
    @Test
    void omittedZoneAndDescriptionStayNull() throws Exception {
        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reservedBody(1, "[5]", 105000, false, null)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.zone").doesNotExist())
                .andExpect(jsonPath("$.description").doesNotExist());
    }

    /**
     * AC-LIST-REG-004: 구역명의 쉼표는 422다. 자동구매 구역 조건의 구분자라({@code AP-REG-009})
     * 쉼표가 든 구역은 어떤 구매자도 지목할 수 없다. 그 밖의 표기는 그대로 저장된다 — 표기
     * 체계가 공연장 것이라 좁히는 만큼 지목할 수 없는 자리가 늘어난다.
     */
    @Test
    void rejectsCommaInZoneAndKeepsOtherNotations() throws Exception {
        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(zoneBody("A,B")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("zone"))
                .andExpect(jsonPath("$.fieldErrors[0].code").value("ZONE_COMMA_NOT_ALLOWED"));

        for (String zone : new String[] {"A", "가", "201", "플로어", "A 구역", "A-1"}) {
            mvc.perform(create()
                            .header("Authorization", "Bearer " + sellerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(zoneBody(zone)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.zone").value(zone));
        }
    }

    /** AC-LIST-REG-006, AC-LIST-PRICE-003: 더치 등록은 price가 없고 dutch가 채워진다. */
    @Test
    void registersDutchListingWithoutPrice() throws Exception {
        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dutchBody(100000, 60000, 10000, 600)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("DUTCH"))
                .andExpect(jsonPath("$.price").doesNotExist())
                .andExpect(jsonPath("$.negotiable").value(false))
                .andExpect(jsonPath("$.dutch.startPrice").value(100000))
                .andExpect(jsonPath("$.currentUnitPrice").value(100000));
    }

    /** AC-LIST-REG-007: 계좌·결제수단이 없으면 스키마 검증보다 먼저 409다. */
    @Test
    void rejectsRegistrationWithoutAccountOrPaymentMethod() throws Exception {
        // 본문이 비어 있어도 409다 — 0단계가 스키마 검증보다 앞선다.
        mvc.perform(create()
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(SELLER_NO_ACCOUNT, Role.USER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LINKED_ACCOUNT_NOT_VERIFIED"));

        mvc.perform(create()
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(SELLER_NO_CARD, Role.USER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_NOT_REGISTERED"));
    }

    /** AC-LIST-DELIV-002: 배송비 필드는 어떤 이름으로 실어도 400이고 매물은 생성되지 않는다. */
    @Test
    void rejectsShippingFeeField() throws Exception {
        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"performanceId":52001,"sessionStartsAt":"2099-09-12T19:30:00+09:00",
                                 "quantity":1,"seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12",
                                 "seatNumbers":[5],"delivery":["SHIPPING"],"type":"NORMAL","price":105000,
                                 "shippingFee":10000}
                                """))
                .andExpect(status().isBadRequest());

        org.assertj.core.api.Assertions.assertThat(countListings()).isZero();
    }

    /**
     * AC-LIST-REG-009: 응답을 못 받은 판매자가 같은 키·같은 본문으로 다시 보내면 원 응답이
     * 재생되고 매물은 한 건뿐이다. 같은 키로 본문을 바꾸면 409이고 두 번째 매물은 생기지 않는다.
     */
    @Test
    void sameKeyReplaysOriginalResponseAndDifferentBodyIsRejected() throws Exception {
        String key = UUID.randomUUID().toString();
        String body = reservedBody(1, "[5]", 105000, false, null);

        String first = mvc.perform(post("/api/listings")
                        .header("Authorization", "Bearer " + sellerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long listingId = mapper.readTree(first).path("listingId").asLong();

        mvc.perform(post("/api/listings")
                        .header("Authorization", "Bearer " + sellerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.listingId").value(listingId))
                .andExpect(jsonPath("$.version").value(0));

        mvc.perform(post("/api/listings")
                        .header("Authorization", "Bearer " + sellerToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reservedBody(1, "[6]", 105000, false, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        org.assertj.core.api.Assertions.assertThat(countListings()).isEqualTo(1);
    }

    /** AC-LIST-REG-009: 키가 없으면 400이고 판매 조건 검사(`LIST-REG-007`)보다도 앞선다. */
    @Test
    void registrationRequiresIdempotencyKey() throws Exception {
        mvc.perform(post("/api/listings")
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reservedBody(1, "[5]", 105000, false, null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));

        mvc.perform(post("/api/listings")
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(SELLER_NO_ACCOUNT, Role.USER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));

        org.assertj.core.api.Assertions.assertThat(countListings()).isZero();
    }

    /** AC-PERF-SESSION-003: 같은 공연·시각이면 회차를 재사용한다. */
    @Test
    void reusesExistingSessionForSamePerformanceAndStart() throws Exception {
        register(reservedBody(1, "[5]", 105000, false, null));
        register(reservedBody(1, "[9]", 99000, false, null));

        Integer sessions = jdbc.sql("SELECT COUNT(*) FROM performance_session WHERE performance_id = 52001")
                .query(Integer.class).single();
        org.assertj.core.api.Assertions.assertThat(sessions).isEqualTo(1);
    }

    /** AC-PERF-SESSION-005·007: 기간 밖과 이미 지난 회차는 422이고 회차·매물 모두 미생성. */
    @Test
    void rejectsSessionOutOfPeriodAndAlreadyStarted() throws Exception {
        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reservedBodyAt("2100-01-05T19:30:00+09:00")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("SESSION_OUT_OF_PERIOD"));

        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reservedBodyAt("2026-09-05T19:30:00+09:00")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("SESSION_ALREADY_STARTED"));

        Integer sessions = jdbc.sql("SELECT COUNT(*) FROM performance_session WHERE performance_id IN (52001,52002)").query(Integer.class).single();
        org.assertj.core.api.Assertions.assertThat(sessions).isZero();
        org.assertj.core.api.Assertions.assertThat(countListings()).isZero();
    }

    // ---- 상세 조회 ---------------------------------------------------------

    /** 공개 읽기이며 토큰 없이도 200이다. 판매자 표시값이 함께 실린다. */
    @Test
    void detailIsPublicAndCarriesSellerFields() throws Exception {
        long listingId = register(reservedBody(1, "[5]", 105000, false, null));

        mvc.perform(get("/api/listings/{id}", listingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sellerNickname").value("판매자"))
                .andExpect(jsonPath("$.sellerReviewScore").value(4.6))
                .andExpect(jsonPath("$.performanceId").value(PARSED))
                .andExpect(jsonPath("$.pricedAt").exists())
                // 비로그인이면 남은 제안 횟수를 알 수 없다.
                .andExpect(jsonPath("$.remainingOfferCount").doesNotExist());
    }

    /** OFFER-OFFER-003·005·006: 협상 가능 매물을 구매자가 보면 세 파생값이 채워진다. */
    @Test
    void detailCarriesOfferDerivedValuesForBuyer() throws Exception {
        long listingId = register(negotiableBody());

        mvc.perform(get("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offerAvailable").value(true))
                // ceil(132000 × 0.1 / 1000) × 1000
                .andExpect(jsonPath("$.minOfferedPrice").value(14000))
                .andExpect(jsonPath("$.remainingOfferCount").value(3));

        // 판매자 본인이 보면 제안 대상이 아니다.
        mvc.perform(get("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offerAvailable").value(false))
                .andExpect(jsonPath("$.minOfferedPrice").doesNotExist());
    }

    /** 더치 상세는 매번 계산한 현재가를 싣고 저장 컬럼을 건드리지 않는다(LIST-DUTCH-001·002). */
    @Test
    void dutchDetailComputesCurrentPriceWithoutUpdatingRows() throws Exception {
        long listingId = register(dutchBody(100000, 60000, 10000, 600));
        // 25분 전에 시작한 것으로 되돌린다 — 하락 2회.
        jdbc.sql("UPDATE listing_dutch SET started_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 25 MINUTE) WHERE listing_id = :id")
                .param("id", listingId).update();

        mvc.perform(get("/api/listings/{id}", listingId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentUnitPrice").value(80000))
                .andExpect(jsonPath("$.discountRate").value(39))
                .andExpect(jsonPath("$.dutch.nextUnitPrice").value(70000))
                .andExpect(jsonPath("$.version").value(0));
    }

    /** 숨겨진 매물은 상세에서 404다(LIST-STATE-003). */
    @Test
    void hiddenListingIsNotFound() throws Exception {
        long listingId = register(reservedBody(1, "[5]", 105000, false, null));
        jdbc.sql("UPDATE listing SET deleted_at = UTC_TIMESTAMP(6) WHERE id = :id")
                .param("id", listingId).update();

        mvc.perform(get("/api/listings/{id}", listingId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LISTING_NOT_FOUND"));
    }

    // ---- 수정 -------------------------------------------------------------

    /** AC-LIST-PRICE-002, AC-LIST-STATE-002: 가격 인하는 version을 올리고 상한 위반은 422다. */
    @Test
    void updatesPriceAndBumpsVersion() throws Exception {
        long listingId = register(reservedBody(1, "[5]", 105000, false, null));

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"price\":98000,\"delivery\":[\"PIN\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.price").value(98000))
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.delivery", hasSize(1)));

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1,\"price\":140000}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PRICE_EXCEEDS_FACE_VALUE"));
    }

    /**
     * AC-OFFER-OFFER-015: 수정으로 받을 수 없게 된 PENDING 제안은 같은 트랜잭션에서 거절된다. 남겨 두면
     * 판매자가 공개가보다 비싼 제안을 수락할 수 있고, 구매자는 한 매물에 PENDING 하나뿐이라 새 제안도 못 낸다.
     */
    @Test
    void editRejectsOffersThatNoLongerFit() throws Exception {
        long listingId = register(negotiableBody());
        long above = pendingOffer(listingId, 90000);
        long below = pendingOffer(listingId, 50000);

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"price\":80000}"))
                .andExpect(status().isOk());

        assertThat(offerStatus(above)).isEqualTo("REJECTED");
        assertThat(offerStatus(below)).isEqualTo("PENDING");

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1,\"negotiable\":false}"))
                .andExpect(status().isOk());

        assertThat(offerStatus(below)).isEqualTo("REJECTED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification WHERE user_id = :buyer AND type = 'OFFER_REJECTED'")
                .param("buyer", BUYER).query(Integer.class).single()).isEqualTo(2);
    }

    /** version 불일치는 409이고 타인 매물은 403이다(§1.3). */
    @Test
    void rejectsStaleVersionAndForeignListing() throws Exception {
        long listingId = register(reservedBody(1, "[5]", 105000, false, null));

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":7,\"price\":98000}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + buyerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"price\":98000}"))
                .andExpect(status().isForbidden());
    }

    /** 매물 쓰기의 액터는 그 매물의 판매자뿐이다(listing-api.md). 관리자 화면에도 매물을 고치는 경로는 없다. */
    @Test
    void adminCannotEditOrHideSomeoneElsesListing() throws Exception {
        long listingId = register(reservedBody(1, "[5]", 105000, false, null));
        String adminToken = tokens.issueAccessToken(BUYER, Role.ADMIN);

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"price\":98000}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/listings/{id}/hide", listingId)
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isForbidden());
    }

    /**
     * AC-LIST-STATE-002: {@code description}만 보내면 상태를 보지 않지만, 다른 필드와 함께
     * 보내면 그 요청 전체가 통상 규칙으로 판정된다.
     */
    @Test
    void descriptionOnlyEditSkipsStatusCheckButMixedEditDoesNot() throws Exception {
        long listingId = register(reservedBody(1, "[5]", 105000, false, null));
        jdbc.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id")
                .param("id", listingId).update();

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"description\":\"설명만 고친다\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("설명만 고친다"))
                .andExpect(jsonPath("$.version").value(1));

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1,\"description\":\"같이 보낸다\",\"price\":98000}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LISTING_NOT_AVAILABLE"));
    }

    /** AC-LIST-DUTCH-007: 시작된 더치의 파라미터 수정과 NORMAL 되돌리기. */
    @Test
    void rejectsDutchParameterEditAfterStartAndReverseTypeChange() throws Exception {
        long listingId = register(dutchBody(100000, 60000, 10000, 600));
        jdbc.sql("UPDATE listing_dutch SET started_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 5 MINUTE) WHERE listing_id = :id")
                .param("id", listingId).update();

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"dutch":{"startPrice":100000,"floorPrice":60000,
                                 "stepAmount":5000,"stepIntervalSec":600,"startedAt":"2026-09-01T15:00:00+09:00"}}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUTCH_AUCTION_STARTED"));

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"type\":\"NORMAL\",\"price\":90000}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FIELD_NOT_EDITABLE"));

        Integer stepAmount = jdbc.sql("SELECT step_amount FROM listing_dutch WHERE listing_id = :id")
                .param("id", listingId).query(Integer.class).single();
        org.assertj.core.api.Assertions.assertThat(stepAmount).isEqualTo(10000);
    }

    /** NORMAL → DUTCH 전환은 price를 NULL로, negotiable을 false로 강제한다(§3 부수 효과 6). */
    @Test
    void convertsNormalToDutch() throws Exception {
        long listingId = register(negotiableBody());

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"type":"DUTCH","dutch":{"startPrice":100000,"floorPrice":60000,
                                 "stepAmount":10000,"stepIntervalSec":600,"startedAt":"2099-09-01T15:00:00+09:00"}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("DUTCH"))
                .andExpect(jsonPath("$.price").doesNotExist())
                .andExpect(jsonPath("$.negotiable").value(false))
                .andExpect(jsonPath("$.dutch.stepAmount").value(10000));
    }

    /** 좌석유형 전환은 옛 유형 전용 컬럼을 비운다(§3 부수 효과 7). */
    @Test
    void seatTypeChangeClearsOldTypeColumns() throws Exception {
        long listingId = register(reservedBody(2, "[5,7]", 105000, true, null));

        mvc.perform(patch("/api/listings/{id}", listingId)
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"seatType":"STANDING","entryNo":[11,12],
                                 "sellerAttestedAdjacent":false}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.seatType").value("STANDING"))
                .andExpect(jsonPath("$.floor").doesNotExist())
                .andExpect(jsonPath("$.rowNo").doesNotExist())
                .andExpect(jsonPath("$.seatNumbers").doesNotExist())
                .andExpect(jsonPath("$.entryNo", hasSize(2)));
    }

    @Test
    void missingSeatTypeAndNullNumbersReturnValidationErrors() throws Exception {
        String base = reservedBody(1, "[5]", 105000, false, null);
        for (String body : java.util.List.of(base.replace("\"RESERVED\"", "null"),
                base.replace("[5]", "[null]"), base.replace("\"PIN\"", "null"))) {
            mvc.perform(create().header("Authorization", "Bearer " + sellerToken)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isUnprocessableEntity());
        }
    }

    @Test
    void forbiddenFieldsRemainForbiddenWhenExplicitlyNull() throws Exception {
        String body = reservedBody(1, "[5]", 105000, false, null).replace("\"type\":", "\"entryNo\":null,\"type\":");
        mvc.perform(create().header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("SEAT_FIELDS_NOT_ALLOWED"));
    }

    @Test
    void unchangedPatchStillConsumesVersion() throws Exception {
        long id = register(reservedBody(1, "[5]", 105000, false, null));
        mvc.perform(patch("/api/listings/{id}", id).header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"price\":105000}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        mvc.perform(patch("/api/listings/{id}", id).header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1,\"description\":null}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
    }

    @Test
    void eligibilityPrecedesUnknownFieldValidation() throws Exception {
        mvc.perform(create()
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(SELLER_NO_ACCOUNT, Role.USER))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"shippingFee\":3000}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LINKED_ACCOUNT_NOT_VERIFIED"));
    }

    @Test
    void descriptionLengthAndImmutableSessionAreValidated() throws Exception {
        long id = register(reservedBody(1, "[5]", 105000, false, null));
        mvc.perform(patch("/api/listings/{id}", id).header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"description\":\"" + "가".repeat(1001) + "\"}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(patch("/api/listings/{id}", id).header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"version\":0,\"performanceId\":1}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FIELD_NOT_EDITABLE"));
    }

    /**
     * 이모지로 길이 상한을 넘겨도 500이 아니라 422다.
     *
     * <p>{@code listing.description}은 VARCHAR(1000)이고 MySQL은 <b>문자</b>를, 자바
     * {@code String.length()}는 <b>UTF-16 코드유닛</b>을 센다. 이모지 하나는 자바에서 2, DB에서
     * 1이므로 자바 쪽 검사가 항상 더 엄격하다 — 이 관계가 깨지는 순간(자바 상한을 DB보다 크게
     * 잡거나 아예 없애는 순간) 검증을 통과한 본문이 INSERT에서 터져
     * {@code DataIntegrityViolationException}이 되고, 사용자는 고칠 수 없는 오류를 본다.
     *
     * <p>그래서 두 방향을 같이 고정한다. 코드유닛 1002자(이모지 501개)는 422로 막히고,
     * 딱 1000자(이모지 500개, DB로는 500문자)는 저장되어 그대로 돌아온다 — 이모지가 깨져서
     * 돌아오지 않는다는 것까지 값 비교로 확인한다.
     */
    @Test
    void emojiDescriptionOverflowsAsValidationErrorNotServerError() throws Exception {
        String ticket = "\uD83C\uDF9F";
        long id = register(reservedBody(1, "[6]", 105000, false, null));

        mvc.perform(patch("/api/listings/{id}", id).header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"description\":\"" + ticket.repeat(501) + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("description"));

        String atLimit = ticket.repeat(500);
        mvc.perform(patch("/api/listings/{id}", id).header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"description\":\"" + atLimit + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value(atLimit));
    }

    @Test
    void reservationIsVisibleOnlyToSellerAndReservedBuyer() throws Exception {
        long id = register(reservedBody(1, "[5]", 105000, false, null));
        jdbc.sql("UPDATE listing SET status='RESERVED',reserved_buyer_id=:buyer,reserved_until=DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 10 MINUTE) WHERE id=:id")
                .param("buyer", BUYER).param("id", id).update();
        mvc.perform(get("/api/listings/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.reservedBuyerId").doesNotExist())
                .andExpect(jsonPath("$.reservedUntil").doesNotExist());
        for (String token : java.util.List.of(sellerToken, buyerToken)) {
            mvc.perform(get("/api/listings/{id}", id).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.reservedBuyerId").value(BUYER))
                    .andExpect(jsonPath("$.reservedUntil").isString());
        }
        mvc.perform(get("/api/listings/{id}", id)
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(SELLER_NO_ACCOUNT, Role.USER)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reservedBuyerId").doesNotExist());
    }

    // ---- 픽스처 헬퍼 -------------------------------------------------------

    /** 등록 요청. 요청마다 새 멱등키를 싣는다 — 같은 키 재요청은 아래 멱등 테스트만 쓴다. */
    // ---- 판매 정지(AP-ORDER-006·ACC-SANCT-003) ----------------------------------

    @Test
    void temporarilySuspendedSellerCannotRegisterAndLearnsWhenItEnds() throws Exception {
        jdbc.sql("UPDATE `user` SET seller_status='TEMPORARILY_SUSPENDED', sell_suspended_until='2099-01-02 03:04:05' WHERE id=52001").update();

        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reservedBody(2, "[5,7]", 105000, true, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SELLER_SUSPENDED"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(jsonPath("$.sellerStatus").value("TEMPORARILY_SUSPENDED"))
                .andExpect(jsonPath("$.sellSuspendedUntil").value("2099-01-02T12:04:05+09:00"));

        org.assertj.core.api.Assertions.assertThat(countListings()).isZero();
    }

    @Test
    void permanentlySuspendedSellerGetsNoEndDate() throws Exception {
        jdbc.sql("UPDATE `user` SET seller_status='PERMANENTLY_SUSPENDED' WHERE id=52001").update();

        mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reservedBody(2, "[5,7]", 105000, true, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.sellerStatus").value("PERMANENTLY_SUSPENDED"))
                // 필드는 있고 값이 null이다. 빠지면 화면이 "모른다"와 "끝나지 않는다"를 구분하지 못한다.
                .andExpect(jsonPath("$.sellSuspendedUntil").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$").value(org.hamcrest.Matchers.hasKey("sellSuspendedUntil")));
    }

    /**
     * 등록과 제재가 겹치는 순간. 등록이 "정상"을 읽은 뒤 제재가 먼저 끝나 버리면, 제재가 내릴 때는
     * 없던 매물이 나중에 커밋되어 정지된 판매자의 매물이 팔린다. 그래서 읽은 상태를 잡아 둔다.
     */
    @Test
    void sellerStatusStaysPutUntilRegistrationCommits() {
        new org.springframework.transaction.support.TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            eligibility.requireEligible(SELLER);

            // 잠긴 행은 건너뛰라고 물어 "제재가 지금 이 행을 잡을 수 있는가"만 본다.
            var lockable = java.util.concurrent.CompletableFuture.supplyAsync(() ->
                    jdbc.sql("SELECT id FROM `user` WHERE id = 52001 FOR UPDATE SKIP LOCKED").query(Long.class).list());

            org.assertj.core.api.Assertions.assertThat(lockable.join()).isEmpty();
        });
    }

    private static MockHttpServletRequestBuilder create() {
        return post("/api/listings").header("Idempotency-Key", UUID.randomUUID().toString());
    }

    private long register(String body) throws Exception {
        String response = mvc.perform(create()
                        .header("Authorization", "Bearer " + sellerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).path("listingId").asLong();
    }

    private long pendingOffer(long listingId, int price) {
        jdbc.sql("""
                INSERT INTO price_offer (listing_id, buyer_id, offered_price, status, created_at, updated_at)
                VALUES (:listing, :buyer, :price, 'PENDING', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """).param("listing", listingId).param("buyer", BUYER).param("price", price).update();
        return jdbc.sql("SELECT MAX(id) FROM price_offer").query(Long.class).single();
    }

    private String offerStatus(long offerId) {
        return jdbc.sql("SELECT status FROM price_offer WHERE id = :id").param("id", offerId).query(String.class).single();
    }

    private Integer countListings() {
        return jdbc.sql("SELECT COUNT(*) FROM listing WHERE seller_id IN (52001,52002,52003)").query(Integer.class).single();
    }

    private static String reservedBody(
            int quantity, String seatNumbers, int price, boolean adjacent, Integer faceValue) {

        return """
                {"performanceId":%d,"sessionStartsAt":"2099-09-12T19:30:00+09:00",
                 "quantity":%d,"seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12",
                 "seatNumbers":%s,"sellerAttestedAdjacent":%s,"delivery":["PIN","SHIPPING"],
                 "type":"NORMAL","price":%d%s}
                """.formatted(PARSED, quantity, seatNumbers, adjacent, price,
                faceValue == null ? "" : ",\"faceValue\":" + faceValue);
    }

    /** 좌석번호를 매번 바꾼다 — 같은 회차·좌석으로 여러 건 올리면 다른 규칙에 걸린다. */
    private static int zoneSeat = 100;

    private static String zoneBody(String zone) {
        return """
                {"performanceId":%d,"sessionStartsAt":"2099-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[%d],
                 "zone":"%s","delivery":["PIN"],"type":"NORMAL","price":105000}
                """.formatted(PARSED, ++zoneSeat, zone);
    }

    private static String reservedBodyAt(String sessionStartsAt) {
        return """
                {"performanceId":%d,"sessionStartsAt":"%s","quantity":1,"seatType":"RESERVED",
                 "seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":["PIN"],"type":"NORMAL","price":105000}
                """.formatted(PARSED, sessionStartsAt);
    }

    private static String negotiableBody() {
        return """
                {"performanceId":%d,"sessionStartsAt":"2099-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":["PIN"],"type":"NORMAL","price":105000,"negotiable":true}
                """.formatted(PARSED);
    }

    private static String dutchBody(int startPrice, int floorPrice, int stepAmount, int stepIntervalSec) {
        return """
                {"performanceId":%d,"sessionStartsAt":"2099-09-12T19:30:00+09:00","quantity":1,
                 "seatType":"RESERVED","seatGrade":"VIP","floor":1,"rowNo":"12","seatNumbers":[5],
                 "delivery":["ONSITE"],"type":"DUTCH",
                 "dutch":{"startPrice":%d,"floorPrice":%d,"stepAmount":%d,"stepIntervalSec":%d,
                          "startedAt":"2099-09-01T15:00:00+09:00"}}
                """.formatted(PARSED, startPrice, floorPrice, stepAmount, stepIntervalSec);
    }
}
