package com.getit.agent;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestAdmins;
import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 자동구매 에이전트 API의 계약. 정본은 docs/api/trade-api.md §3이다.
 *
 * <p>실제 MySQL(Testcontainers)에 붙는다. JSON 컬럼 세 개와 낙관적 잠금이 걸린 경로라
 * H2로는 검증되지 않는다.
 *
 * <p>매칭 엔진({@code S15P21B105-44})이 아직 없으므로 등록 응답의 {@code status}는 항상
 * {@code ACTIVE}다 — §3의 "체결 시 DONE/PAYMENT_FAILED/PAYMENT_PENDING" 표는 그 티켓에서
 * 완성된다. 여기서는 "체결 매물 없음" 행만 검증한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AgentApiTest {

    private static final long OWNER = 8001L;
    private static final long OTHER = 8002L;
    private static final long PERFORMANCE = 9001L;
    private static final long SESSION = 9101L;
    private static final long PERFORMANCE_2 = 9002L;
    private static final long SESSION_2 = 9102L;
    private static final long CARD = 9201L;
    private static final long OTHER_CARD = 9202L;
    private static final long REVOKED_CARD = 9203L;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private JwtTokenService tokenService;

    private String token;
    private String otherToken;

    @BeforeEach
    void setUp() {
        insertUser(OWNER, "owner@getit.test", "owner");
        insertUser(OTHER, "other@getit.test", "other");

        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-AGENT', '테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        // 만료 상한이 24시간으로 결정되도록 회차를 멀리 둔다.
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :performanceId, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", SESSION).param("performanceId", PERFORMANCE).update();

        insertCard(CARD, OWNER, "ACTIVE", true, false);
        insertCard(OTHER_CARD, OTHER, "ACTIVE", true, false);
        insertCard(REVOKED_CARD, OWNER, "REVOKED", true, false);

        token = tokenService.issueAccessToken(OWNER, Role.USER);
        otherToken = tokenService.issueAccessToken(OTHER, Role.USER);
    }

    // ---- 등록 -----------------------------------------------------------

    @Test
    @DisplayName("등록하면 ACTIVE·version 0으로 생기고 조건이 그대로 돌아온다")
    void register() throws Exception {
        mockMvc.perform(createRequest(body(CARD, 120000, 2, "RESERVED", "[\"VIP\"]", "\"minFloor\":1,\"maxFloor\":1,", true)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.maxUnitPrice").value(120000))
                .andExpect(jsonPath("$.seatGrades[0]").value("VIP"))
                .andExpect(jsonPath("$.minFloor").value(1)).andExpect(jsonPath("$.maxFloor").value(1))
                .andExpect(jsonPath("$.adjacentOnly").value(true))
                .andExpect(jsonPath("$.orderId").doesNotExist());
    }

    @Test
    @DisplayName("복수 선택 조건은 생략해도 null이 아니라 빈 배열이다")
    void multiSelectConditionsAreNeverNull() throws Exception {
        String minimal = """
                {"performanceId":%d,"maxUnitPrice":50000,"quantity":1,"paymentMethodId":%d,
                 "expiresAt":"%s"}
                """.formatted(PERFORMANCE, CARD, plusHoursKst(3));

        mockMvc.perform(post("/api/automatic-purchases")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "minimal-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(minimal))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.seatGrades").isArray())
                .andExpect(jsonPath("$.seatGrades").isEmpty())
                .andExpect(jsonPath("$.minFloor").isEmpty())
                .andExpect(jsonPath("$.deliveryMethods").isEmpty())
                .andExpect(jsonPath("$.seatType").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    @DisplayName("Idempotency-Key가 없으면 400이다")
    void idempotencyKeyRequired() throws Exception {
        mockMvc.perform(post("/api/automatic-purchases")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(CARD, 120000, 1, null, "[]", "", false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
    }

    @Test
    @DisplayName("같은 키·같은 지문의 재전송은 새 에이전트를 만들지 않고 원 응답을 재생한다")
    void idempotentReplay() throws Exception {
        String payload = body(CARD, 120000, 1, null, "[]", "", false);
        // createRequest()는 매번 새 키를 붙이므로 여기서는 요청을 직접 짠다.
        String first = mockMvc.perform(post("/api/automatic-purchases")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "replay-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        // 이 시점에 같은 공연의 ACTIVE 에이전트가 이미 있다 — 재생이 등록 제한보다 먼저 일어나야 201이다.
        String second = mockMvc.perform(post("/api/automatic-purchases")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "replay-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        // 바이트 단위로 같지는 않다 — 저장 컬럼이 MySQL JSON이라 키 순서와 공백이 정규화된다.
        // 계약이 요구하는 것은 "같은 응답"이지 "같은 바이트"가 아니므로 의미로 비교한다.
        org.skyscreamer.jsonassert.JSONAssert.assertEquals(first, second, true);
        org.assertj.core.api.Assertions.assertThat(countAgents()).isEqualTo(1);
    }

    // ---- 검증 -----------------------------------------------------------

    @Test
    @DisplayName("연석 조건은 지정석 2매 이상에서만 쓸 수 있다")
    void adjacencyNotApplicable() throws Exception {
        mockMvc.perform(createRequest(body(CARD, 120000, 1, "RESERVED", "[]", "", true)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='ADJACENCY_NOT_APPLICABLE')]").exists());
    }

    @Test
    @DisplayName("층 조건은 지정석에서만, 단가는 1000원 단위다")
    void floorAndPriceRules() throws Exception {
        mockMvc.perform(createRequest(body(CARD, 120500, 1, "STANDING", "[]", "\"minFloor\":2,\"maxFloor\":2,", false)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='FLOOR_REQUIRES_RESERVED_SEAT_TYPE')]").exists())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='MAX_UNIT_PRICE_INVALID')]").exists());
    }

    @Test
    @DisplayName("장당 최대가격은 1,000만원 이하다")
    void maxUnitPriceRange() throws Exception {
        mockMvc.perform(createRequest(body(CARD, 10_001_000, 1, null, "[]", "", false)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='maxUnitPrice' && @.code=='MAX_UNIT_PRICE_INVALID')]").exists());
    }

    /**
     * 층은 후보 목록에 매이지 않는다({@code AP-REG-009}). 그 공연에 그런 층의 매물이 하나도
     * 없어도 등록은 된다 — 안 잡힐 뿐이다. 서버가 보는 것은 범위의 모양뿐이다.
     */
    @Test
    @DisplayName("층 범위는 후보와 무관하게 저장되고 하한이 상한보다 크면 422다")
    void floorRangeIgnoresAggregate() throws Exception {
        // 이 공연에는 매물이 한 건도 없다. 그래도 41~42층이 그대로 저장된다.
        mockMvc.perform(createRequest(body(CARD, 120000, 1, "RESERVED", "[]", "\"minFloor\":41,\"maxFloor\":42,", false)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.minFloor").value(41))
                .andExpect(jsonPath("$.maxFloor").value(42));

        mockMvc.perform(createRequest(body(CARD, 120000, 1, "RESERVED", "[]", "\"minFloor\":5,\"maxFloor\":3,", false)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='FLOOR_RANGE_INVALID')]").exists());

        mockMvc.perform(createRequest(body(CARD, 120000, 1, "RESERVED", "[]", "\"minFloor\":100,\"maxFloor\":null,", false)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='FLOOR_RANGE_INVALID')]").exists());
    }

    @Test
    @DisplayName("매수는 판매 매물과 동일하게 1매 이상 20매 이하다")
    void quantityRange() throws Exception {
        mockMvc.perform(createRequest(body(CARD, 120000, 21, null, "[]", "", false)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='quantity' && @.code=='QUANTITY_INVALID')]").exists());
    }

    @Test
    @DisplayName("구역과 앞번호 범위를 조건으로 저장하고 응답에 그대로 싣는다")
    void storesZonesAndFrontNumberRange() throws Exception {
        String payload = """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":120000,"quantity":1,
                 "paymentMethodId":%d,"seatType":"RESERVED","seatGrades":[],"minFloor":1,"maxFloor":1,
                 "zones":["A구역","플로어"],"minFrontNumber":5,"maxFrontNumber":15,
                 "adjacentOnly":false,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """.formatted(PERFORMANCE, SESSION, CARD, plusHoursKst(3));

        mockMvc.perform(createRequest(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.zones[0]").value("A구역"))
                .andExpect(jsonPath("$.zones[1]").value("플로어"))
                .andExpect(jsonPath("$.minFrontNumber").value(5))
                .andExpect(jsonPath("$.maxFrontNumber").value(15));
    }

    @Test
    @DisplayName("열 범위는 지정석에서만 쓸 수 있고 하한이 상한보다 크면 422다")
    void rowRangeRules() throws Exception {
        String standing = """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":120000,"quantity":1,
                 "paymentMethodId":%d,"seatType":"STANDING","seatGrades":[],"minFloor":null,"maxFloor":null,
                 "zones":[],"minRowNo":3,
                 "adjacentOnly":false,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """.formatted(PERFORMANCE, SESSION, CARD, plusHoursKst(3));
        mockMvc.perform(createRequest(standing))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='ROW_REQUIRES_RESERVED_SEAT_TYPE')]").exists());

        String inverted = """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":120000,"quantity":1,
                 "paymentMethodId":%d,"seatType":"RESERVED","seatGrades":[],"minFloor":null,"maxFloor":null,
                 "zones":[],"minRowNo":12,"maxRowNo":3,
                 "adjacentOnly":false,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """.formatted(PERFORMANCE, SESSION, CARD, plusHoursKst(3));
        mockMvc.perform(createRequest(inverted))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='ROW_RANGE_INVALID')]").exists());

        String ok = """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":120000,"quantity":1,
                 "paymentMethodId":%d,"seatType":"RESERVED","seatGrades":[],"minFloor":null,"maxFloor":null,
                 "zones":[],"minRowNo":3,"maxRowNo":12,
                 "adjacentOnly":false,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """.formatted(PERFORMANCE, SESSION, CARD, plusHoursKst(3));
        mockMvc.perform(createRequest(ok))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.minRowNo").value(3))
                .andExpect(jsonPath("$.maxRowNo").value(12));
    }

    @Test
    @DisplayName("이미 시작한 회차를 지목하면 422다 — 잡을 수 없는 자동구매가 공연당 한 자리를 차지하지 않는다")
    void startedSessionRejected() throws Exception {
        long started = SESSION + 1;
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :performanceId, DATE_SUB(NOW(6), INTERVAL 1 HOUR), NOW(6))
                """).param("id", started).param("performanceId", PERFORMANCE).update();
        String body = """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":120000,"quantity":1,
                 "paymentMethodId":%d,"seatType":null,"seatGrades":[],"minFloor":null,"maxFloor":null,
                 "zones":[],"adjacentOnly":false,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """;

        mockMvc.perform(createRequest(body.formatted(PERFORMANCE, started, CARD, plusHoursKst(3))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.field=='sessionId' && @.code=='SESSION_ALREADY_STARTED')]").exists());
        mockMvc.perform(createRequest(body.formatted(PERFORMANCE, SESSION, CARD, plusHoursKst(3))))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("구역은 열한 개째부터 422다 — 후보 없는 공연의 직접 입력 상한이 서버에도 있다")
    void zoneCountCapped() throws Exception {
        String many = """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":120000,"quantity":1,
                 "paymentMethodId":%d,"seatType":null,"seatGrades":[],"minFloor":null,"maxFloor":null,
                 "zones":["1","2","3","4","5","6","7","8","9","10","11"],
                 "adjacentOnly":false,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """.formatted(PERFORMANCE, SESSION, CARD, plusHoursKst(3));

        mockMvc.perform(createRequest(many))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='ZONE_INVALID')]").exists());
    }

    @Test
    @DisplayName("앞번호 하한이 상한보다 크면 422다")
    void frontNumberRangeInverted() throws Exception {
        String payload = """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":120000,"quantity":1,
                 "paymentMethodId":%d,"seatType":"RESERVED","seatGrades":[],"minFloor":null,"maxFloor":null,
                 "zones":[],"minFrontNumber":30,"maxFrontNumber":10,
                 "adjacentOnly":false,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """.formatted(PERFORMANCE, SESSION, CARD, plusHoursKst(3));

        mockMvc.perform(createRequest(payload))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='FRONT_NUMBER_RANGE_INVALID')]").exists());
    }

    @Test
    @DisplayName("좌석유형 없이 앞번호 하한만 보내면 422다")
    void frontNumberNeedsSeatType() throws Exception {
        String payload = """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":120000,"quantity":1,
                 "paymentMethodId":%d,"seatType":null,"seatGrades":[],"minFloor":null,"maxFloor":null,
                 "zones":[],"minFrontNumber":5,
                 "adjacentOnly":false,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """.formatted(PERFORMANCE, SESSION, CARD, plusHoursKst(3));

        mockMvc.perform(createRequest(payload))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='FRONT_NUMBER_REQUIRES_SEAT_TYPE')]").exists());
    }

    @Test
    @DisplayName("단수 zone 필드는 여전히 스키마에 없어 400이다")
    void singularZoneFieldStillRejected() throws Exception {
        String payload = """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":120000,"quantity":1,
                 "paymentMethodId":%d,"seatType":null,"seatGrades":[],"minFloor":null,"maxFloor":null,
                 "zone":"A구역",
                 "adjacentOnly":false,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """.formatted(PERFORMANCE, SESSION, CARD, plusHoursKst(3));

        mockMvc.perform(createRequest(payload))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    @DisplayName("만료시각이 24시간을 넘으면 422다")
    void expiresAtOutOfRange() throws Exception {
        String payload = """
                {"performanceId":%d,"maxUnitPrice":50000,"quantity":1,"paymentMethodId":%d,
                 "expiresAt":"%s"}
                """.formatted(PERFORMANCE, CARD, plusHoursKst(30));

        mockMvc.perform(createRequest(payload))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[?(@.code=='EXPIRES_AT_OUT_OF_RANGE')]").exists());
    }

    // ---- 결제수단 상태 ----------------------------------------------------

    @Test
    @DisplayName("해지된 결제수단은 422가 아니라 409다")
    void revokedPaymentMethodIsConflict() throws Exception {
        mockMvc.perform(createRequest(body(REVOKED_CARD, 50000, 1, null, "[]", "", false)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_METHOD_INVALID"));
    }

    @Test
    @DisplayName("타인 소유 결제수단은 존재를 숨기지 않고 403이다")
    void othersPaymentMethodIsForbidden() throws Exception {
        mockMvc.perform(createRequest(body(OTHER_CARD, 50000, 1, null, "[]", "", false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    /** 관리자도 남의 카드로 자동구매를 걸 수 없다 — 걸리면 남의 카드가 관리자의 구매로 승인된다. */
    @Test
    @DisplayName("관리자도 남의 결제수단으로는 등록할 수 없다 — 403")
    void adminCannotUseOthersPaymentMethod() throws Exception {
        TestAdmins.grant(jdbcClient, OWNER);
        token = tokenService.issueAccessToken(OWNER, Role.ADMIN);
        mockMvc.perform(createRequest(body(OTHER_CARD, 50000, 1, null, "[]", "", false)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    // ---- 수정·연장·취소 ---------------------------------------------------

    @Test
    @DisplayName("수정하면 version이 오르고 우선순위 축(createdAt)이 현재로 밀린다")
    void updateMovesPriorityBack() throws Exception {
        long agentId = createAgent();
        Instant before = createdAtOf(agentId);
        Thread.sleep(20);

        mockMvc.perform(patch("/api/automatic-purchases/" + agentId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"maxUnitPrice\":135000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.maxUnitPrice").value(135000));

        org.assertj.core.api.Assertions.assertThat(createdAtOf(agentId)).isAfter(before);
    }

    @Test
    @DisplayName("version이 어긋나면 409이고 아무것도 바뀌지 않는다")
    void versionConflictChangesNothing() throws Exception {
        long agentId = createAgent();

        mockMvc.perform(patch("/api/automatic-purchases/" + agentId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":7,\"maxUnitPrice\":135000}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        mockMvc.perform(get("/api/automatic-purchases/" + agentId).header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.maxUnitPrice").value(120000));
    }

    @Test
    @DisplayName("version이 없으면 400 VERSION_REQUIRED다")
    void versionRequired() throws Exception {
        long agentId = createAgent();

        mockMvc.perform(delete("/api/automatic-purchases/" + agentId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VERSION_REQUIRED"));
    }

    @Test
    @DisplayName("취소하면 CANCELLED가 되고 그 뒤 수정은 409 AGENT_NOT_MUTABLE이다")
    void cancelThenNotMutable() throws Exception {
        long agentId = createAgent();

        mockMvc.perform(delete("/api/automatic-purchases/" + agentId + "?version=0")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(patch("/api/automatic-purchases/" + agentId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1,\"maxUnitPrice\":50000}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_NOT_MUTABLE"));
    }

    @Test
    @DisplayName("연장은 축약 응답을 주고 우선순위를 뒤로 보낸다")
    void extend() throws Exception {
        long agentId = createAgent();

        mockMvc.perform(post("/api/automatic-purchases/" + agentId + "/extend")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"expiresAt\":\"%s\"}".formatted(plusHoursKst(6))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.expiresAt").exists())
                // 축약 표현이라 조건 필드는 싣지 않는다.
                .andExpect(jsonPath("$.maxUnitPrice").doesNotExist());
    }

    // ---- 소유·조회 --------------------------------------------------------

    @Test
    @DisplayName("타인 에이전트는 403, 없는 에이전트는 404다")
    void ownershipAndNotFound() throws Exception {
        long agentId = createAgent();

        mockMvc.perform(get("/api/automatic-purchases/" + agentId)
                        .header("Authorization", "Bearer " + otherToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        mockMvc.perform(get("/api/automatic-purchases/999999").header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AGENT_NOT_FOUND"));
    }

    /** 내 카드가 걸린 조건이다. 읽기뿐 아니라 바꾸는 요청도 남의 것이면 하나도 되지 않는다. */
    @Test
    @DisplayName("타인의 자동구매는 수정·연장·취소·재생성이 모두 403이고 그대로 남는다")
    void othersCannotChangeMyAgent() throws Exception {
        long agentId = createAgent();
        String later = plusHoursKst(6);

        for (var request : java.util.List.of(
                patch("/api/automatic-purchases/" + agentId).content("{\"version\":0,\"maxUnitPrice\":1000000}"),
                post("/api/automatic-purchases/" + agentId + "/extend").content("{\"version\":0,\"expiresAt\":\"" + later + "\"}"),
                delete("/api/automatic-purchases/" + agentId + "?version=0"),
                post("/api/automatic-purchases/" + agentId + "/recreate").header("Idempotency-Key", "others-recreate")
                        .content("{\"expiresAt\":\"" + later + "\"}"))) {
            mockMvc.perform(request.header("Authorization", "Bearer " + otherToken).contentType(MediaType.APPLICATION_JSON))
                    .andExpect(status().isForbidden());
        }

        org.assertj.core.api.Assertions.assertThat(jdbcClient.sql("SELECT CONCAT(status, '/', version) FROM agent").query(String.class).list())
                .containsExactly("ACTIVE/0");
    }

    @Test
    @DisplayName("상세는 허용 다음 행동과 결제수단 요약을 주고 빌링키는 주지 않는다")
    void detailExposesAllowedActionsNotBillingKey() throws Exception {
        long agentId = createAgent();

        mockMvc.perform(get("/api/automatic-purchases/" + agentId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions", org.hamcrest.Matchers.containsInAnyOrder(
                        "PATCH", "EXTEND", "CANCEL")))
                .andExpect(jsonPath("$.paymentMethod.maskedNumber").value("100576******8098"))
                .andExpect(jsonPath("$.paymentMethod.billingKey").doesNotExist());
    }

    @Test
    @DisplayName("목록은 본인 것만 주고 상태로 거를 수 있다")
    void listIsScopedAndFilterable() throws Exception {
        long cancelled = createAgent();
        // 같은 공연에 진행 중인 것은 하나뿐이므로(AP-REG-010) 먼저 것을 끝낸 뒤 둘째를 건다.
        jdbcClient.sql("UPDATE agent SET status = 'CANCELLED' WHERE id = :id").param("id", cancelled).update();
        long active = createAgent();

        mockMvc.perform(get("/api/automatic-purchases").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.hasNext").value(false));

        mockMvc.perform(get("/api/automatic-purchases?status=ACTIVE")
                        .header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(active));

        mockMvc.perform(get("/api/automatic-purchases").header("Authorization", "Bearer " + otherToken))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    @DisplayName("목록의 DONE 에이전트는 orderId를 싣는다")
    void listCarriesOrderIdForDone() throws Exception {
        long agentId = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'DONE' WHERE id = :id").param("id", agentId).update();
        long orderId = insertOrderFor(agentId);

        mockMvc.perform(get("/api/automatic-purchases")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == %d)].orderId".formatted(agentId)).value((int) orderId));
    }

    @Test
    @DisplayName("알 수 없는 status 값은 400이 아니라 422다")
    void unknownStatusIsValidationFailure() throws Exception {
        mockMvc.perform(get("/api/automatic-purchases?status=SLEEPING")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    // ---- 재생성 -----------------------------------------------------------

    @Test
    @DisplayName("종결된 에이전트만 재생성할 수 있고 원본은 그대로 남는다")
    void recreate() throws Exception {
        long agentId = createAgent();

        // ACTIVE는 재생성 대상이 아니다.
        mockMvc.perform(recreate(agentId, "recreate-1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_NOT_RECREATABLE"));

        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_FAILED' WHERE id = :id")
                .param("id", agentId).update();

        mockMvc.perform(recreate(agentId, "recreate-2"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.sourceAgentId").value(agentId))
                // 조건은 원본에서 복사된다.
                .andExpect(jsonPath("$.maxUnitPrice").value(120000));

        // 원본은 종결 상태와 version을 그대로 유지한다.
        mockMvc.perform(get("/api/automatic-purchases/" + agentId).header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.status").value("PAYMENT_FAILED"))
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    @DisplayName("같은 원본을 두 번 재생성하지 않는다")
    void recreateOncePerSource() throws Exception {
        long source = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_FAILED' WHERE id = :id")
                .param("id", source).update();

        mockMvc.perform(recreate(source, "key-1")).andExpect(status().isCreated());
        mockMvc.perform(recreate(source, "key-2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_ALREADY_RECREATED"));

        // 두 번째 요청이 행을 남기지 않았는지 — 원본 + 첫 재생성 = 2건
        org.assertj.core.api.Assertions.assertThat(countAgents()).isEqualTo(2);
    }

    // ---- 공연당 하나(AP-REG-010) --------------------------------------------

    @Test
    @DisplayName("같은 공연에 진행 중인 에이전트가 있으면 두 번째 등록은 409이고 행이 늘지 않는다")
    void secondAgentForSamePerformanceIsConflict() throws Exception {
        createAgent();

        mockMvc.perform(createRequest(body(CARD, 90000, 1, null, "[]", "", false)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE"));
        org.assertj.core.api.Assertions.assertThat(countAgents()).isEqualTo(1);

        // PAYMENT_PENDING도 진행 중으로 센다.
        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_PENDING'").update();
        mockMvc.perform(createRequest(body(CARD, 90000, 1, null, "[]", "", false)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE"));
    }

    /**
     * 등록 화면이 공연을 고른 순간 이 조회로 미리 알린다. 프런트의 {@code toQuery}는 반복 값을
     * 쉼표로 이어 보내므로 그 모양도 반복 파라미터와 같게 풀려야 한다.
     */
    @Test
    @DisplayName("진행 중 목록을 공연으로 거를 수 있고 status는 쉼표로 이어 보내도 된다")
    void listFiltersInProgressByPerformance() throws Exception {
        long running = createAgent();
        insertPerformance(PERFORMANCE_2, SESSION_2);
        jdbcClient.sql("""
                INSERT INTO agent (user_id, payment_method_id, performance_id, max_unit_price, quantity,
                                   expires_at, status, version, created_at, updated_at)
                VALUES (:user, :card, :performance, 50000, 1, DATE_ADD(NOW(6), INTERVAL 1 HOUR),
                        'ACTIVE', 0, NOW(6), NOW(6))
                """).param("user", OWNER).param("card", CARD).param("performance", PERFORMANCE_2).update();

        mockMvc.perform(get("/api/automatic-purchases?status=ACTIVE,PAYMENT_PENDING&performanceId=" + PERFORMANCE)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(running));
    }

    @Test
    @DisplayName("진행 중인 것이 종결되면 같은 공연에 다시 등록할 수 있다")
    void terminatedAgentDoesNotCount() throws Exception {
        long first = createAgent();
        mockMvc.perform(delete("/api/automatic-purchases/" + first + "?version=0")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        mockMvc.perform(createRequest(body(CARD, 90000, 1, null, "[]", "", false)))
                .andExpect(status().isCreated());

        // 종결 상태는 전부 세지 않는다.
        jdbcClient.sql("UPDATE agent SET status = 'EXPIRED' WHERE status = 'ACTIVE'").update();
        mockMvc.perform(createRequest(body(CARD, 90000, 1, null, "[]", "", false)))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("다른 공연과 다른 회원은 제한과 무관하다")
    void limitIsPerMemberAndPerformance() throws Exception {
        createAgent();
        insertPerformance(PERFORMANCE_2, SESSION_2);

        String otherPerformance = """
                {"performanceId":%d,"maxUnitPrice":50000,"quantity":1,"paymentMethodId":%d,
                 "expiresAt":"%s"}
                """.formatted(PERFORMANCE_2, CARD, plusHoursKst(3));
        mockMvc.perform(createRequest(otherPerformance)).andExpect(status().isCreated());

        mockMvc.perform(post("/api/automatic-purchases")
                        .header("Authorization", "Bearer " + otherToken)
                        .header("Idempotency-Key", "other-member-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(OTHER_CARD, 90000, 1, null, "[]", "", false)))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("재생성도 같은 공연에 다른 진행 중 에이전트가 있으면 409다")
    void recreateIsLimitedToo() throws Exception {
        long source = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_FAILED' WHERE id = :id")
                .param("id", source).update();
        long blocker = createAgent();

        mockMvc.perform(recreate(source, "recreate-limit-1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_ALREADY_ACTIVE_FOR_PERFORMANCE"));
        org.assertj.core.api.Assertions.assertThat(countAgents()).isEqualTo(2);

        // 막던 것을 취소하면 같은 원본을 다시 재생성할 수 있다 — 409가 재생성 1회를 쓰지 않았다.
        mockMvc.perform(delete("/api/automatic-purchases/" + blocker + "?version=0")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(recreate(source, "recreate-limit-2"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sourceAgentId").value(source));
    }

    /**
     * 같은 회원의 요청이 동시에 몰려도 하나만 생긴다. 잠금이 없으면 여럿이 0건을 세고
     * 여럿이 INSERT한다. 두 건만으로는 경합 창이 좁아 잠금을 빼도 우연히 통과하므로
     * 여덟 건을 한꺼번에 푼다.
     */
    @Test
    @DisplayName("동시 등록 여러 건 중 하나만 생기고 나머지는 409다")
    void concurrentRegistrationsCreateOnlyOne() throws Exception {
        int requests = 8;
        var ready = new java.util.concurrent.CountDownLatch(requests);
        var go = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(requests);
        java.util.List<Integer> statuses = new java.util.ArrayList<>();
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < requests; i++) {
                int price = 10000 * (i + 1);
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return mockMvc.perform(createRequest(body(CARD, price, 1, null, "[]", "", false)))
                            .andReturn().getResponse().getStatus();
                }));
            }
            ready.await();
            go.countDown();
            for (var future : futures) {
                statuses.add(future.get());
            }
        } finally {
            pool.shutdownNow();
        }

        org.assertj.core.api.Assertions.assertThat(statuses).containsOnlyOnce(201);
        org.assertj.core.api.Assertions.assertThat(statuses).filteredOn(s -> s != 201).containsOnly(409);
        org.assertj.core.api.Assertions.assertThat(countAgents()).isEqualTo(1);
    }

    /** 두 기기에서 "다시 등록"을 함께 누른 경우다. 회원 행을 쥐고 둘 다 기다리게 한 뒤 놓는다. */
    @Test
    @DisplayName("같은 원본의 재생성이 동시에 와도 하나만 생긴다 (AP-REG-007)")
    void concurrentRecreationsCreateOnlyOne() throws Exception {
        long source = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_FAILED' WHERE id = :id").param("id", source).update();
        java.util.List<Integer> statuses = new java.util.ArrayList<>();

        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var racers = new TransactionTemplate(transactionManager).execute(tx -> {
                jdbcClient.sql("SELECT u.id FROM `user` u JOIN agent a ON a.user_id = u.id WHERE a.id = :id FOR UPDATE OF u")
                        .param("id", source).query(Long.class).single();
                var started = java.util.stream.Stream.of("recreate-race-1", "recreate-race-2")
                        .map(key -> pool.submit(() -> mockMvc.perform(recreate(source, key))
                                .andReturn().getResponse().getStatus()))
                        .toList();
                org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(10))
                        .until(() -> waitingOnUser() == 2);
                return started;
            });
            for (var racer : racers) {
                statuses.add(racer.get(30, java.util.concurrent.TimeUnit.SECONDS));
            }
        }

        org.assertj.core.api.Assertions.assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        org.assertj.core.api.Assertions.assertThat(countAgents()).isEqualTo(2);
    }

    private int waitingOnUser() {
        return jdbcClient.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'user'
                        """).query(Integer.class).single();
    }

    // ---- 목록에서 숨김(AP-REG-011) -----------------------------------------

    @Test
    @DisplayName("종결된 에이전트를 숨기면 204이고 목록에서 빠지지만 상태·version·상세는 그대로다")
    void hideEndedAgent() throws Exception {
        long agentId = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'EXPIRED' WHERE id = :id").param("id", agentId).update();

        mockMvc.perform(hide(agentId, token)).andExpect(status().isNoContent());

        mockMvc.perform(get("/api/automatic-purchases").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        // 상태로 걸러도 숨긴 것은 나오지 않는다.
        mockMvc.perform(get("/api/automatic-purchases?status=EXPIRED").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.items").isEmpty());
        // 행을 지우지 않는다 — 상세는 계속 열리고 상태와 version이 바뀌지 않는다.
        mockMvc.perform(get("/api/automatic-purchases/" + agentId).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EXPIRED"))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.allowedActions", org.hamcrest.Matchers.containsInAnyOrder("RECREATE", "HIDE")));
        org.assertj.core.api.Assertions.assertThat(hiddenAtOf(agentId)).isNotNull();
    }

    @Test
    @DisplayName("진행 중인 에이전트는 숨길 수 없고 아무것도 바뀌지 않는다")
    void hideInProgressIsConflict() throws Exception {
        long agentId = createAgent();

        mockMvc.perform(hide(agentId, token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_NOT_HIDEABLE"));

        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_PENDING' WHERE id = :id").param("id", agentId).update();
        mockMvc.perform(hide(agentId, token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_NOT_HIDEABLE"));

        org.assertj.core.api.Assertions.assertThat(hiddenAtOf(agentId)).isNull();
    }

    @Test
    @DisplayName("타인 에이전트 숨김은 403, 없는 에이전트는 404다")
    void hideOwnership() throws Exception {
        long agentId = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'CANCELLED' WHERE id = :id").param("id", agentId).update();

        mockMvc.perform(hide(agentId, otherToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(hide(999999L, token))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("AGENT_NOT_FOUND"));

        org.assertj.core.api.Assertions.assertThat(hiddenAtOf(agentId)).isNull();
    }

    @Test
    @DisplayName("이미 숨긴 것을 다시 숨겨도 204이고 처음 숨긴 시각이 남는다")
    void hideIsIdempotent() throws Exception {
        long agentId = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'CANCELLED' WHERE id = :id").param("id", agentId).update();

        mockMvc.perform(hide(agentId, token)).andExpect(status().isNoContent());
        Instant first = hiddenAtOf(agentId);
        mockMvc.perform(hide(agentId, token)).andExpect(status().isNoContent());

        org.assertj.core.api.Assertions.assertThat(hiddenAtOf(agentId)).isEqualTo(first);
    }

    @Test
    @DisplayName("한 번에 숨기면 본인의 종결된 것만 숨기고 개수를 주며 진행 중인 것은 남는다")
    void hideAllEnded() throws Exception {
        long done = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'DONE' WHERE id = :id").param("id", done).update();
        long failed = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_FAILED' WHERE id = :id").param("id", failed).update();
        long active = createAgent();
        // 남의 종결 에이전트는 건드리지 않는다.
        jdbcClient.sql("""
                INSERT INTO agent (user_id, payment_method_id, performance_id, max_unit_price, quantity,
                                   seat_grades, zones, delivery_methods, expires_at, status, version,
                                   created_at, updated_at)
                VALUES (:user, :card, :performance, 50000, 1, '[]', '[]', '[]', NOW(6), 'EXPIRED', 0,
                        NOW(6), NOW(6))
                """).param("user", OTHER).param("card", OTHER_CARD).param("performance", PERFORMANCE).update();

        mockMvc.perform(post("/api/automatic-purchases/hide-ended").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenCount").value(2));

        mockMvc.perform(get("/api/automatic-purchases").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(active));
        mockMvc.perform(get("/api/automatic-purchases").header("Authorization", "Bearer " + otherToken))
                .andExpect(jsonPath("$.items.length()").value(1));
        // 다시 눌러도 새로 숨길 것이 없다.
        mockMvc.perform(post("/api/automatic-purchases/hide-ended").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hiddenCount").value(0));
        // 숨김은 version을 올리지 않는다.
        mockMvc.perform(get("/api/automatic-purchases/" + done).header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.status").value("DONE"))
                .andExpect(jsonPath("$.version").value(0))
                // DONE은 재생성 대상이 아니지만 숨길 수는 있다.
                .andExpect(jsonPath("$.allowedActions", org.hamcrest.Matchers.contains("HIDE")));
    }

    @Test
    @DisplayName("숨겨도 재생성 판정은 그대로다 — 숨긴 원본은 다시 재생성할 수 없고 재생성본을 숨겨도 원본은 recreated다")
    void hidingKeepsRecreationRule() throws Exception {
        long source = createAgent();
        jdbcClient.sql("UPDATE agent SET status = 'PAYMENT_FAILED' WHERE id = :id").param("id", source).update();
        String created = mockMvc.perform(recreate(source, "hide-recreate-1"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recreated").value(false))
                .andReturn().getResponse().getContentAsString();
        long copy = Long.parseLong(created.replaceAll(".*\"id\"\\s*:\\s*(\\d+).*", "$1"));

        // 재생성본이 끝나 숨겨져도 원본은 이미 재생성된 것으로 보인다.
        jdbcClient.sql("UPDATE agent SET status = 'EXPIRED' WHERE id = :id").param("id", copy).update();
        mockMvc.perform(hide(copy, token)).andExpect(status().isNoContent());
        mockMvc.perform(get("/api/automatic-purchases").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(source))
                .andExpect(jsonPath("$.items[0].recreated").value(true));

        // 원본을 숨겨도 재생성 1회는 이미 쓴 것이다(AP-REG-007).
        mockMvc.perform(hide(source, token)).andExpect(status().isNoContent());
        mockMvc.perform(recreate(source, "hide-recreate-2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AGENT_ALREADY_RECREATED"));
        mockMvc.perform(get("/api/automatic-purchases/" + source).header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.recreated").value(true));
        org.assertj.core.api.Assertions.assertThat(countAgents()).isEqualTo(2);
    }

    @Test
    @DisplayName("일시정지 경로는 존재하지 않는다")
    void pauseDoesNotExist() throws Exception {
        long agentId = createAgent();

        mockMvc.perform(post("/api/automatic-purchases/" + agentId + "/pause")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    // ---- 도우미 -----------------------------------------------------------

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder createRequest(String body) {
        return post("/api/automatic-purchases")
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "create-" + System.nanoTime())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder recreate(
            long sourceAgentId, String idempotencyKey) {
        return post("/api/automatic-purchases/" + sourceAgentId + "/recreate")
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"expiresAt\":\"%s\"}".formatted(plusHoursKst(5)));
    }

    private String body(long cardId, int price, int quantity, String seatType,
            String seatGrades, String floorRange, boolean adjacentOnly) {
        return """
                {"performanceId":%d,"sessionId":%d,"maxUnitPrice":%d,"quantity":%d,
                 "paymentMethodId":%d,"seatType":%s,"seatGrades":%s,%s
                 "adjacentOnly":%s,"deliveryMethods":["PIN"],"expiresAt":"%s"}
                """.formatted(PERFORMANCE, SESSION, price, quantity, cardId,
                seatType == null ? "null" : "\"" + seatType + "\"",
                seatGrades, floorRange, adjacentOnly, plusHoursKst(3));
    }

    private long createAgent() throws Exception {
        String response = mockMvc.perform(
                        createRequest(body(CARD, 120000, 2, "RESERVED", "[\"VIP\"]", "\"minFloor\":1,\"maxFloor\":1,", true)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return Long.parseLong(response.replaceAll(".*\"id\"\\s*:\\s*(\\d+).*", "$1"));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder hide(
            long agentId, String bearer) {
        return post("/api/automatic-purchases/" + agentId + "/hide").header("Authorization", "Bearer " + bearer);
    }

    private Instant hiddenAtOf(long agentId) {
        return jdbcClient.sql("SELECT hidden_at FROM agent WHERE id = :id")
                .param("id", agentId)
                .query((rs, n) -> Utc.fromDb(rs, "hidden_at"))
                // NULL이 정상 값이라 single()을 쓰지 않는다.
                .list().get(0);
    }

    private long countAgents() {
        return jdbcClient.sql("SELECT COUNT(*) FROM agent").query(Long.class).single();
    }

    private Instant createdAtOf(long agentId) {
        return jdbcClient.sql("SELECT created_at FROM agent WHERE id = :id")
                .param("id", agentId)
                .query((rs, n) -> Utc.fromDb(rs, "created_at"))
                .single();
    }

    /** DONE 에이전트에 딸린 주문 하나를 만든다. 매물·결제도 최소한으로 함께 넣는다. */
    private long insertOrderFor(long agentId) {
        jdbcClient.sql("""
                INSERT INTO listing
                    (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                     seat_numbers, seller_attested_adjacent, delivery, price, face_value,
                     status, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                        '[5]', TRUE, '["PIN"]', 120000, 120000, 'SOLD', NOW(6), NOW(6))
                """).param("seller", OTHER).param("session", SESSION).update();
        long listingId = jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();

        jdbcClient.sql("""
                INSERT INTO payment
                    (listing_id, agent_id, buyer_id, payment_method_id, unit_price, quantity,
                     shipping_fee, total_amount, provider_order_id, status, created_at, updated_at)
                VALUES (:listing, :agent, :buyer, :card, 120000, 2, 0, 240000, :providerOrderId,
                        'SUCCEEDED', NOW(6), NOW(6))
                """).param("listing", listingId).param("agent", agentId).param("buyer", OWNER)
                .param("card", CARD).param("providerOrderId", "order-agent-" + agentId).update();
        long paymentId = jdbcClient.sql("SELECT MAX(id) FROM payment").query(Long.class).single();

        jdbcClient.sql("""
                INSERT INTO `order`
                    (payment_id, listing_id, buyer_id, agent_id, price, quantity, shipping_fee,
                     total_amount, delivery_method, status, created_at, updated_at)
                VALUES (:payment, :listing, :buyer, :agent, 120000, 2, 0, 240000, 'PIN', 'PAID',
                        NOW(6), NOW(6))
                """).param("payment", paymentId).param("listing", listingId).param("buyer", OWNER)
                .param("agent", agentId).update();
        return jdbcClient.sql("SELECT MAX(id) FROM `order`").query(Long.class).single();
    }

    private void insertPerformance(long id, long sessionId) {
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, :kopisId, '다른 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", id).param("kopisId", "PF-AGENT-" + id).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :performanceId, DATE_ADD(NOW(6), INTERVAL 30 DAY), NOW(6))
                """).param("id", sessionId).param("performanceId", id).update();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                """).param("id", id).param("email", email).param("nickname", nickname).update();
    }

    private void insertCard(long id, long userId, String status, boolean hasBillingKey, boolean revoking) {
        jdbcClient.sql("""
                INSERT INTO payment_method
                    (id, user_id, billing_key, issuer_code, masked_number, alias, status,
                     revocation_requested_at, created_at, updated_at)
                VALUES (:id, :userId, :billingKey, 'SHINHAN', '100576******8098', '신한 자동결제',
                        :status, :revoking, NOW(6), NOW(6))
                """)
                .param("id", id)
                .param("userId", userId)
                .param("billingKey", hasBillingKey ? "bk-" + id : null)
                .param("status", status)
                .param("revoking", revoking ? Instant.now() : null)
                .update();
    }

    private static String plusHoursKst(int hours) {
        return com.getit.common.time.Kst.format(Instant.now().plus(hours, ChronoUnit.HOURS));
    }
}
