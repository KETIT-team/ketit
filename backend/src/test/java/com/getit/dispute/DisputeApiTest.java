package com.getit.dispute;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.willThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.Contention;
import com.getit.TestAdmins;
import com.getit.TestDatabase;
import com.getit.TestcontainersConfiguration;
import com.getit.common.time.Utc;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.SellerSanctionService;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.order.OrderStatus;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import com.getit.refund.RefundRepository;
import com.getit.settlement.SettlementRepository;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 분쟁 접수·조회·판정의 계약. 정본은 trade-api.md §4·§5와 order-api.md §4~§6.3이다.
 *
 * <p>가장 중요한 것은 <b>여덟 번째 화살표</b>다 — {@code CONFIRMED} 주문의 접수 가능 여부가
 * 정산 이체 실행 여부로 갈린다({@code ESCROW-STATE-006}).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "getit.scheduling.enabled=false",
        "getit.evidence.root=${java.io.tmpdir}/getit-evidence-test"
})
class DisputeApiTest {

    private static final long BUYER = 3001L;
    private static final long SELLER = 3002L;
    private static final long OUTSIDER = 3003L;
    private static final long ADMIN = 3004L;
    private static final long OTHER_ADMIN = 3005L;
    private static final long PERFORMANCE = 3101L;
    private static final long SESSION = 3201L;
    private static final int TOTAL = 213_000;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcClient jdbcClient;

    @Autowired
    private TestDatabase testDatabase;

    @Autowired
    private JwtTokenService tokenService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private DisputeRepository disputeRepository;

    @Autowired
    private DisputeEvidenceRepository evidenceRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private SettlementRepository settlementRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EvidenceStorage evidenceStorage;

    @MockitoBean
    private SellerSanctionService sellerSanctionService;

    /** 분쟁 알림 SMS의 링크를 들여다보려고 둔다. 실제 발송기는 이 경로와 무관하다. */
    @MockitoBean
    private com.getit.account.SmsSender smsSender;

    private String buyerToken;
    private String sellerToken;
    private String outsiderToken;
    private String adminToken;
    private long listingId;
    private long orderId;

    @BeforeEach
    void setUp() {
        insertUser(BUYER, "buyer@getit.test", "구매자");
        insertUser(SELLER, "seller@getit.test", "판매자");
        insertUser(OUTSIDER, "third@getit.test", "제삼자");
        insertUser(ADMIN, "admin@getit.test", "관리자");
        insertVerifiedAccount(SELLER);

        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-DISPUTE', '분쟁 테스트 공연', '2026-09-01', '2026-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, DATE_ADD(NOW(6), INTERVAL 3 DAY), NOW(6))
                """).param("id", SESSION).param("pid", PERFORMANCE).update();

        listingId = insertListing(true);
        orderId = insertOrder();

        buyerToken = tokenService.issueAccessToken(BUYER, Role.USER);
        sellerToken = tokenService.issueAccessToken(SELLER, Role.USER);
        outsiderToken = tokenService.issueAccessToken(OUTSIDER, Role.USER);
        TestAdmins.grant(jdbcClient, ADMIN);
        adminToken = tokenService.issueAccessToken(ADMIN, Role.ADMIN);
    }

    // ---- 접수 -----------------------------------------------------------

    @Test
    @DisplayName("접수하면 분쟁·증빙·주문 전이가 함께 기록된다")
    void openCreatesEverything() throws Exception {
        mockMvc.perform(open(0, "FALSE_ADJACENCY")
                        .file(image("seat-a.jpg"))
                        .file(video("entrance.mp4", 12)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.resolution").doesNotExist())
                .andExpect(jsonPath("$.order.status").value("DISPUTED"))
                .andExpect(jsonPath("$.order.version").value(1))
                .andExpect(jsonPath("$.evidence.length()").value(2))
                .andExpect(jsonPath("$.evidence[1].mimeType").value("video/mp4"));

        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.DISPUTED);
        assertThat(disputeRepository.findByOrderId(orderId)).isPresent();
    }

    @Test
    @DisplayName("응답 어디에도 파일 경로가 없다")
    void filePathIsNeverExposed() throws Exception {
        String body = mockMvc.perform(open(0, "OTHER").file(image("seat.jpg")))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("filePath").doesNotContain("file_path");
        assertThat(body).contains("/api/disputes/");
        // 실제 저장 경로는 DB에만 있다.
        assertThat(evidenceRepository.findAll().getFirst().getFilePath()).isNotBlank();
    }

    @Test
    @DisplayName("구매자만 접수할 수 있다")
    void onlyBuyerCanOpen() throws Exception {
        mockMvc.perform(multipart("/api/orders/" + orderId + "/disputes")
                        .file(payload(0, "OTHER"))
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isForbidden());

        assertThat(disputeRepository.findAll()).isEmpty();
    }

    // ---- 여덟 번째 화살표 ---------------------------------------------------

    @Test
    @DisplayName("이체가 안 나간 CONFIRMED 주문은 분쟁을 받는다")
    void confirmedWithoutTransferIsDisputable() throws Exception {
        confirmOrder(false);

        mockMvc.perform(open(1, "TICKET_INFO_MISMATCH"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.order.status").value("DISPUTED"));

        // 이미 만들어진 정산 행은 지우지 않는다. 이체만 보류한다.
        assertThat(settlementRepository.findByOrderId(orderId)).isPresent();
    }

    @Test
    @DisplayName("이체가 이미 나간 CONFIRMED 주문은 409다 — 돈을 되찾을 수단이 없다")
    void confirmedAfterTransferIsConflict() throws Exception {
        confirmOrder(true);

        mockMvc.perform(open(1, "TICKET_INFO_MISMATCH"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SETTLEMENT_ALREADY_TRANSFERRED"));

        assertThat(disputeRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("공연 시작 +24시간이 지나면 상태와 무관하게 409다. 404가 아니다")
    void afterWindowIsConflict() throws Exception {
        jdbcClient.sql("UPDATE performance_session SET starts_at = DATE_SUB(NOW(6), INTERVAL 2 DAY) "
                        + "WHERE id = :id")
                .param("id", SESSION).update();

        mockMvc.perform(open(0, "OTHER"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("AUTO_CONFIRM_PASSED"));
    }

    @Test
    @DisplayName("주문당 분쟁은 하나다 — 판정이 끝난 뒤에도 새로 열 수 없다")
    void oneDisputePerOrderForever() throws Exception {
        mockMvc.perform(open(0, "OTHER")).andExpect(status().isCreated());

        mockMvc.perform(open(1, "OTHER"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISPUTE_ALREADY_OPEN"));

        long disputeId = disputeRepository.findByOrderId(orderId).orElseThrow().getId();
        resolve(disputeId, "SELLER_WON", 0, 1).andExpect(status().isOk());

        mockMvc.perform(open(2, "OTHER"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISPUTE_ALREADY_RESOLVED"));
    }

    // ---- 연석 규칙 --------------------------------------------------------

    @Test
    @DisplayName("판매자가 연석을 표기하지 않았으면 허위 연석 분쟁이 성립하지 않는다")
    void adjacencyRequiresAttestation() throws Exception {
        jdbcClient.sql("UPDATE listing SET seller_attested_adjacent = FALSE WHERE id = :id")
                .param("id", listingId).update();

        mockMvc.perform(open(0, "FALSE_ADJACENCY"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ADJACENCY_NOT_ATTESTED"));

        // 같은 매물이라도 다른 사유는 받는다.
        mockMvc.perform(open(0, "OTHER")).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("스탠딩 매물에는 연석 분쟁이 성립하지 않는다")
    void standingHasNoAdjacency() throws Exception {
        jdbcClient.sql("UPDATE listing SET seat_type = 'STANDING', seat_numbers = NULL WHERE id = :id")
                .param("id", listingId).update();

        mockMvc.perform(open(0, "FALSE_ADJACENCY"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ADJACENCY_NOT_APPLICABLE"));
    }

    // ---- 증빙 검증 --------------------------------------------------------

    @Test
    @DisplayName("이미지는 3장까지다")
    void tooManyImages() throws Exception {
        mockMvc.perform(open(0, "OTHER")
                        .file(image("1.jpg")).file(image("2.jpg"))
                        .file(image("3.jpg")).file(image("4.jpg")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("EVIDENCE_TOO_MANY"));

        assertThat(disputeRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("영상은 1개까지고 30초를 넘을 수 없다")
    void videoLimits() throws Exception {
        mockMvc.perform(open(0, "OTHER").file(video("a.mp4", 5)).file(video("b.mp4", 5)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VIDEO_TOO_MANY"));

        mockMvc.perform(open(0, "OTHER").file(video("long.mp4", 31)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VIDEO_TOO_LONG"));

        mockMvc.perform(open(0, "OTHER").file(video("edge.mp4", 30)))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("확장자가 아니라 실제 바이트로 판정한다")
    void sniffsRealBytes() throws Exception {
        MockMultipartFile disguised = new MockMultipartFile(
                "evidence", "photo.jpg", "image/jpeg", Mp4Fixtures.notMedia());

        mockMvc.perform(open(0, "OTHER").file(disguised))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("EVIDENCE_TYPE_NOT_ALLOWED"));
    }

    /**
     * {@code dispute_evidence.original_name}은 VARCHAR(255)인데 파일명은 요청자가 정한다.
     * 검증이 없으면 300자짜리 이름이 INSERT까지 가서 {@code DataIntegrityViolationException}이
     * 되고, 사용자는 자기가 무엇을 고쳐야 하는지 알 수 없는 오류를 본다. 422로 먼저 끊는다.
     *
     * <p>이모지 이름도 같이 확인한다. 자바 {@code length()}는 UTF-16 코드유닛, MySQL은 문자를
     * 세므로 이모지는 자바 쪽에서만 2로 셈된다 — 즉 <b>자바 검사가 항상 DB보다 엄격하다.</b>
     * 이모지 100개(자바 204, DB 104)는 통과해야 하고, 이 관계가 뒤집히면 검증을 통과한 이름이
     * 저장에서 터진다.
     */
    @Test
    @DisplayName("파일 이름이 컬럼 길이를 넘으면 422다")
    void rejectsOverlongFileName() throws Exception {
        mockMvc.perform(open(0, "OTHER").file(image("가".repeat(300) + ".jpg")))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        String ticket = "\uD83C\uDF9F";
        mockMvc.perform(open(0, "OTHER").file(image(ticket.repeat(100) + ".jpg")))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("H.264가 아닌 MP4는 받지 않는다")
    void rejectsNonH264() throws Exception {
        MockMultipartFile other = new MockMultipartFile(
                "evidence", "clip.mp4", "video/mp4", Mp4Fixtures.notH264(5));

        mockMvc.perform(open(0, "OTHER").file(other))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("EVIDENCE_TYPE_NOT_ALLOWED"));
    }

    // ---- 조회 -----------------------------------------------------------

    @Test
    @DisplayName("구매자는 자신이 접수한 분쟁 목록만 최신순으로 본다")
    void buyerListsOwnDisputes() throws Exception {
        long disputeId = openAndGetId("TICKET_NOT_DELIVERED");

        mockMvc.perform(get("/api/disputes")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(disputeId))
                .andExpect(jsonPath("$.items[0].orderId").value(orderId))
                .andExpect(jsonPath("$.items[0].reason").value("TICKET_NOT_DELIVERED"))
                .andExpect(jsonPath("$.items[0].status").value("OPEN"))
                .andExpect(jsonPath("$.items[0].performanceTitle").value("분쟁 테스트 공연"))
                .andExpect(jsonPath("$.items[0].sessionStartsAt").value(org.hamcrest.Matchers.endsWith("+09:00")))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());

        mockMvc.perform(get("/api/disputes")
                        .header("Authorization", "Bearer " + outsiderToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    @DisplayName("분쟁 목록은 최신순 커서 페이지다 — 같은 시각이면 id가 경계를 가르고 겹치거나 빠지지 않는다")
    void buyerDisputeListPagesNewestFirst() throws Exception {
        long first = openAndGetId("TICKET_NOT_DELIVERED");
        // 주문당 분쟁 하나는 서비스 규칙이라 DB에 직접 넣어 같은 구매자의 분쟁을 늘린다. 두 건은 같은 시각이다.
        jdbcClient.sql("UPDATE dispute SET created_at = '2026-09-01 00:00:00' WHERE id = :id").param("id", first).update();
        for (int i = 0; i < 2; i++) {
            jdbcClient.sql("""
                    INSERT INTO dispute(order_id,reason,description,status,created_at,updated_at)
                    VALUES (:order,'OTHER','페이지 테스트','OPEN','2026-09-02 00:00:00',NOW(6))
                    """).param("order", orderId).update();
        }
        java.util.List<Long> newer = jdbcClient.sql("SELECT id FROM dispute WHERE order_id = :order AND id <> :first ORDER BY id DESC")
                .param("order", orderId).param("first", first).query(Long.class).list();

        String page1 = mockMvc.perform(get("/api/disputes").param("limit", "2")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(newer.get(0)))
                .andExpect(jsonPath("$.items[1].id").value(newer.get(1)))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();
        String cursor = com.jayway.jsonpath.JsonPath.read(page1, "$.nextCursor");

        mockMvc.perform(get("/api/disputes").param("limit", "2").param("cursor", cursor)
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(first))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("분쟁 목록 항목마다 자기 주문의 공연명·회차 시각이 실린다 — 다른 공연의 주문과 섞이지 않는다")
    void buyerDisputeListCarriesPerformanceOfEachOrder() throws Exception {
        long first = openAndGetId("TICKET_NOT_DELIVERED");
        jdbcClient.sql("UPDATE dispute SET created_at = '2026-09-01 00:00:00' WHERE id = :id").param("id", first).update();
        // 같은 구매자에게 다른 공연·회차의 매물·주문을 하나 더 만들고, 분쟁은 DB에 직접 넣는다(주문당 분쟁 하나는 서비스 규칙).
        jdbcClient.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-DISPUTE-2', '두 번째 공연', '2026-10-01', '2026-10-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE + 1).update();
        jdbcClient.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :pid, '2026-10-10 11:00:00', NOW(6))
                """).param("id", SESSION + 1).param("pid", PERFORMANCE + 1).update();
        listingId = insertListing(true);
        jdbcClient.sql("UPDATE listing SET session_id = :session WHERE id = :id")
                .param("session", SESSION + 1).param("id", listingId).update();
        // insertOrder()는 결제 provider_order_id가 고정이라 두 번 부르면 유일 제약에 걸린다.
        Payment payment = paymentRepository.saveAndFlush(Payment.forHuman(
                listingId, BUYER, null, 105_000, 2, 3_000, "SHIPPING", 0, "dispute-test-2", null, null));
        long secondOrder = orderRepository.saveAndFlush(Order.paid(
                payment.getId(), listingId, BUYER, null,
                105_000, 2, 3_000, TOTAL, "SHIPPING")).getId();
        jdbcClient.sql("""
                INSERT INTO dispute(order_id,reason,description,status,created_at,updated_at)
                VALUES (:order,'OTHER','두 번째 공연 분쟁','OPEN','2026-09-02 00:00:00',NOW(6))
                """).param("order", secondOrder).update();

        mockMvc.perform(get("/api/disputes")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].orderId").value(secondOrder))
                .andExpect(jsonPath("$.items[0].performanceTitle").value("두 번째 공연"))
                // DB는 UTC다. 11:00Z는 KST 20:00이다.
                .andExpect(jsonPath("$.items[0].sessionStartsAt").value("2026-10-10T20:00:00+09:00"))
                .andExpect(jsonPath("$.items[1].id").value(first))
                .andExpect(jsonPath("$.items[1].performanceTitle").value("분쟁 테스트 공연"));
    }

    @Test
    @DisplayName("분쟁 목록은 모르는 파라미터를 400으로, 범위 밖 limit을 422로 거부한다")
    void buyerDisputeListRejectsUnknownParameters() throws Exception {
        mockMvc.perform(get("/api/disputes").param("status", "OPEN")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mockMvc.perform(get("/api/disputes").param("limit", "101")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("당사자와 관리자만 볼 수 있고 노출 필드가 갈린다")
    void detailIsRoleFiltered() throws Exception {
        long disputeId = openAndGetId();

        mockMvc.perform(get("/api/disputes/" + disputeId)
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderVersion").doesNotExist())
                .andExpect(jsonPath("$.order.totalAmount").value(TOTAL));

        mockMvc.perform(get("/api/disputes/" + disputeId)
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/disputes/" + disputeId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(jsonPath("$.orderVersion").value(1));

        mockMvc.perform(get("/api/disputes/" + disputeId)
                        .header("Authorization", "Bearer " + outsiderToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("증빙은 실제 MIME으로 내려주고 다른 분쟁의 id는 404다")
    void downloadEvidence() throws Exception {
        long disputeId = openAndGetId();
        long evidenceId = evidenceRepository.findAll().getFirst().getId();

        mockMvc.perform(get("/api/disputes/" + disputeId + "/evidence/" + evidenceId)
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("Accept-Ranges", "bytes"));

        mockMvc.perform(get("/api/disputes/" + disputeId + "/evidence/999999")
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EVIDENCE_NOT_FOUND"));

        mockMvc.perform(get("/api/disputes/" + disputeId + "/evidence/" + evidenceId)
                        .header("Authorization", "Bearer " + outsiderToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("관리자 큐는 기본이 OPEN이고 USER 토큰은 403이다")
    void adminQueue() throws Exception {
        long disputeId = openAndGetId();

        mockMvc.perform(get("/api/admin/disputes").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.nextCursor").doesNotExist())
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items[0].disputeId").value(disputeId))
                .andExpect(jsonPath("$.items[0].evidenceCount.image").value(1))
                .andExpect(jsonPath("$.items[0].evidenceCount.video").value(0))
                .andExpect(jsonPath("$.items[0].orderVersion").value(1));

        mockMvc.perform(get("/api/admin/disputes").header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isForbidden());
    }

    /**
     * 관리자가 이 목록만 보고 판정할 수 있어야 한다. 하나라도 빠지면 콘솔이 상세를 다시 읽어야
     * 하고, 그러면 목록이 존재할 이유가 없다. 정본은 order-api.md §4의 응답 예시다.
     */
    @Test
    @DisplayName("큐 항목은 판정에 필요한 필드를 전부 싣는다")
    void adminQueueCarriesJudgementFields() throws Exception {
        openAndGetId();

        mockMvc.perform(get("/api/admin/disputes").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].orderId").value(orderId))
                .andExpect(jsonPath("$.items[0].resolution").doesNotExist())
                .andExpect(jsonPath("$.items[0].orderStatus").value("DISPUTED"))
                .andExpect(jsonPath("$.items[0].buyerId").value(BUYER))
                .andExpect(jsonPath("$.items[0].buyerNickname").value("구매자"))
                .andExpect(jsonPath("$.items[0].sellerId").value(SELLER))
                .andExpect(jsonPath("$.items[0].sellerNickname").value("판매자"))
                .andExpect(jsonPath("$.items[0].performanceTitle").value("분쟁 테스트 공연"))
                .andExpect(jsonPath("$.items[0].totalAmount").value(TOTAL))
                .andExpect(jsonPath("$.items[0].deliveryMethod").value("SHIPPING"))
                .andExpect(jsonPath("$.items[0].sessionStartsAt").exists())
                // 정산·환불 행이 아직 없다. 빈 문자열이 아니라 null이어야 구분된다.
                .andExpect(jsonPath("$.items[0].settlementState").doesNotExist())
                .andExpect(jsonPath("$.items[0].refundState").doesNotExist());
    }

    /**
     * 커서를 받으면서 돌려주지 않으면 2페이지로 갈 방법이 없다. 심사 큐는 기한 경과로 비워지지
     * 않는 상시 큐라({@code ESCROW-DISPUTE-006}) 이 결함이 곧 "손이 닿지 않는 분쟁"이 된다.
     */
    @Test
    @DisplayName("limit을 넘으면 nextCursor로 다음 장을 이어 읽는다")
    void adminQueuePaginates() throws Exception {
        long first = openAndGetId();
        long second = insertExtraOpenDispute();

        String body = mockMvc.perform(get("/api/admin/disputes?limit=1")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].disputeId").value(first))
                .andExpect(jsonPath("$.hasNext").value(true))
                .andExpect(jsonPath("$.nextCursor").isString())
                .andReturn().getResponse().getContentAsString();

        String cursor = com.jayway.jsonpath.JsonPath.read(body, "$.nextCursor");
        mockMvc.perform(get("/api/admin/disputes?limit=1&cursor=" + cursor)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                // 첫 장의 건이 다시 나오지 않는다.
                .andExpect(jsonPath("$.items[0].disputeId").value(second))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    // ---- 판정 -----------------------------------------------------------

    @Test
    @DisplayName("BUYER_WON은 환불을 만들고 주문을 REFUND_PENDING으로 둔다")
    void buyerWon() throws Exception {
        long disputeId = openAndGetId();

        resolve(disputeId, "BUYER_WON", 0, 1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolution").value("BUYER_WON"))
                .andExpect(jsonPath("$.order.status").value("REFUND_PENDING"))
                .andExpect(jsonPath("$.refund.cause").value("DISPUTE_BUYER_WON"))
                .andExpect(jsonPath("$.refund.amount").value(TOTAL))
                .andExpect(jsonPath("$.settlement").doesNotExist());

        assertThat(refundRepository.findByOrderId(orderId)).isPresent();
        assertThat(settlementRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("SELLER_WON은 정산을 만들고 주문을 CONFIRMED로 둔다")
    void sellerWon() throws Exception {
        long disputeId = openAndGetId();

        resolve(disputeId, "SELLER_WON", 0, 1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.settlement.amount").value(TOTAL))
                .andExpect(jsonPath("$.refund").doesNotExist());

        assertThat(refundRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("판정 메모는 저장되어 관리자에게만 다시 보이고 500자를 넘길 수 없다")
    void resolutionNoteIsAuditableAndAdminOnly() throws Exception {
        long disputeId = openAndGetId();
        resolve(disputeId, "SELLER_WON", 0, 1).andExpect(status().isOk());

        mockMvc.perform(get("/api/disputes/" + disputeId)
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolutionNote").value("확인했습니다."))
                .andExpect(jsonPath("$.resolvedBy").value(ADMIN));
        mockMvc.perform(get("/api/disputes/" + disputeId)
                        .header("Authorization", "Bearer " + buyerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolutionNote").doesNotExist())
                .andExpect(jsonPath("$.resolvedBy").doesNotExist());

        // 픽스처를 처음부터 다시 만든다. 테스트 앞의 초기화는 리스너가 하므로 여기서는 직접 비운다.
        testDatabase.reset();
        setUp();
        long another = openAndGetId();
        String tooLong = "가".repeat(501);
        mockMvc.perform(post("/api/admin/disputes/" + another + "/resolve")
                        .header("Authorization", "Bearer " + adminToken)
                        .header("Idempotency-Key", "resolve-long-note")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0,\"orderVersion\":1,\"resolution\":\"SELLER_WON\",\"note\":\"" + tooLong + "\"}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("note"));
        assertThat(disputeRepository.findById(another).orElseThrow().isOpen()).isTrue();
    }

    @Test
    @DisplayName("허위 연석 BUYER_WON에서만 제재가 걸린다")
    void sanctionOnlyForFalseAdjacency() throws Exception {
        long disputeId = openAndGetId("FALSE_ADJACENCY");
        resolve(disputeId, "BUYER_WON", 0, 1).andExpect(status().isOk());

        org.mockito.Mockito.verify(sellerSanctionService)
                .recordViolation(SELLER, disputeId, "FALSE_ADJACENCY");
    }

    @Test
    @DisplayName("다른 사유의 BUYER_WON에는 제재가 없다")
    void noSanctionForOtherReasons() throws Exception {
        long disputeId = openAndGetId("TICKET_NOT_DELIVERED");
        resolve(disputeId, "BUYER_WON", 0, 1).andExpect(status().isOk());

        org.mockito.Mockito.verify(sellerSanctionService, org.mockito.Mockito.never())
                .recordViolation(org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"TICKET_NOT_DELIVERED", "TICKET_INFO_MISMATCH", "UNUSABLE_OR_DUPLICATE_TICKET", "FALSE_FACE_VALUE"})
    @DisplayName("판매자 귀책 사유로 환불을 승인하면 판매자 취소와 같은 페널티를 청구한다 (ESCROW-PT-004)")
    void sellerFaultRefundChargesPenalty(String reason) throws Exception {
        long disputeId = openAndGetId(reason);

        // 페널티가 없으면 티켓을 안 보내고 분쟁에서 지는 쪽이 직접 취소(10%)보다 싸다.
        resolve(disputeId, "BUYER_WON", 0, 1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.penalty.amount").value(21_300))
                .andExpect(jsonPath("$.penalty.status").value("REQUESTED"));

        assertThat(jdbcClient.sql("""
                        SELECT seller_id, amount, status FROM cancellation_penalty WHERE order_id = :id
                        """).param("id", orderId).query().singleRow())
                .containsEntry("seller_id", SELLER)
                .containsEntry("amount", 21_300)
                .containsEntry("status", "REQUESTED");
        // 판매자는 왜 카드에 청구가 들어오는지 판정 알림에서 알아야 한다.
        assertThat(jdbcClient.sql("""
                        SELECT body FROM notification WHERE user_id = :id AND type = 'DISPUTE_RESOLVED'
                        """).param("id", SELLER).query(String.class).single())
                .contains("21,300원");
    }

    @ParameterizedTest
    @ValueSource(strings = {"FALSE_ADJACENCY", "OTHER"})
    @DisplayName("허위 연석(제재로 처벌)과 귀책을 특정할 수 없는 기타 사유의 환불 승인에는 페널티가 없다")
    void noPenaltyForSanctionedOrUnattributedReasons(String reason) throws Exception {
        long disputeId = openAndGetId(reason);

        resolve(disputeId, "BUYER_WON", 0, 1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.penalty").value(org.hamcrest.Matchers.nullValue()));

        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM cancellation_penalty").query(Integer.class).single())
                .isZero();
    }

    @Test
    @DisplayName("환불을 거절하면 사유와 무관하게 페널티가 없다")
    void noPenaltyWhenSellerWins() throws Exception {
        long disputeId = openAndGetId("TICKET_NOT_DELIVERED");

        resolve(disputeId, "SELLER_WON", 0, 1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.penalty").value(org.hamcrest.Matchers.nullValue()));

        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM cancellation_penalty").query(Integer.class).single())
                .isZero();
    }

    @Test
    @DisplayName("version 둘 중 하나라도 어긋나면 409이고 아무것도 바뀌지 않는다")
    void resolveRequiresBothVersions() throws Exception {
        long disputeId = openAndGetId();

        resolve(disputeId, "BUYER_WON", 9, 1)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
        resolve(disputeId, "BUYER_WON", 0, 9)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        assertThat(disputeRepository.findById(disputeId).orElseThrow().isOpen()).isTrue();
        assertThat(refundRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("이미 판정된 분쟁은 다시 판정할 수 없다")
    void cannotResolveTwice() throws Exception {
        long disputeId = openAndGetId();
        resolve(disputeId, "SELLER_WON", 0, 1).andExpect(status().isOk());

        resolve(disputeId, "BUYER_WON", 1, 2)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DISPUTE_NOT_OPEN"));
    }

    @Test
    @DisplayName("분쟁 접수·판정 알림 경로는 두 당사자 모두 분쟁 상세(/disputes/{disputeId})다 (AP-NOTIFY-001)")
    void disputeNotificationsLinkToDisputeDetail() throws Exception {
        // SMS를 대기줄에 넣으려면 켜짐 설정과 인증된 번호가 있어야 한다(ACC-PHONE-004).
        enableSms(BUYER, "01077778888");
        enableSms(SELLER, "01077779999");
        // 주문과 분쟁은 테스트마다 한 행씩 늘어, 앞서 돈 테스트 수에 따라 두 id가 같아진다(무작위 순서 실행에서 실측).
        jdbcClient.sql("ALTER TABLE dispute AUTO_INCREMENT = " + (orderId + 1000)).update();

        long disputeId = openAndGetId();
        resolve(disputeId, "SELLER_WON", 0, 1).andExpect(status().isOk());

        // 두 값이 달라야 주문 id와 분쟁 id를 혼동했는지 판별된다.
        assertThat(disputeId).isNotEqualTo(orderId);
        // 발송은 여기서 하지 않는다 — 대기줄 등록까지만 확인한다(AP-NOTIFY-001).
        org.mockito.Mockito.verifyNoInteractions(smsSender);
        for (long userId : new long[] {BUYER, SELLER}) {
            List<String> paths = jdbcClient.sql("""
                            SELECT d.path FROM notification_delivery d
                              JOIN notification n ON n.id = d.notification_id
                             WHERE d.user_id = :userId AND d.channel = 'SMS'
                               AND n.type IN ('DISPUTE_OPENED', 'DISPUTE_RESOLVED')
                            """).param("userId", userId).query(String.class).list();
            // 접수 한 건 + 판정 한 건. 접수 폼(/trade/{orderId}/dispute)은 분쟁이 이미 있으면 오류다.
            assertThat(paths).as("user %d", userId)
                    .hasSize(2)
                    .containsOnly("/disputes/" + disputeId);
        }

        // 판매자도 그 경로가 부르는 상세를 볼 수 있어야 같은 경로를 줄 수 있다.
        mockMvc.perform(get("/api/disputes/" + disputeId)
                        .header("Authorization", "Bearer " + sellerToken))
                .andExpect(status().isOk());
    }

    private void enableSms(long userId, String phoneNumber) {
        jdbcClient.sql("""
                        UPDATE `user` SET phone_number = :phone, phone_verified_at = NOW(6)
                         WHERE id = :id
                        """).param("phone", phoneNumber).param("id", userId).update();
        jdbcClient.sql("""
                        INSERT INTO notification_channel_setting (user_id, channel, enabled, updated_at)
                        VALUES (:userId, 'SMS', TRUE, NOW(6))
                        """).param("userId", userId).update();
    }

    @Test
    @DisplayName("DB 교착으로 되돌아간 판정은 같은 키로 다시 보내면 처리된다 — 409를 저장해 되풀이하지 않는다")
    void resolutionRolledBackByDeadlockCanBeRetriedWithTheSameKey() throws Exception {
        long disputeId = openAndGetId("FALSE_ADJACENCY");
        willThrow(new CannotAcquireLockException("Deadlock found when trying to get lock"))
                .willDoNothing()
                .given(sellerSanctionService).recordViolation(anyLong(), anyLong(), anyString());

        resolve(disputeId, "BUYER_WON", 0, 1, "same-key").andExpect(status().isConflict());
        assertThat(refundRepository.findByOrderId(orderId)).isEmpty();

        // 화면은 내용이 같은 판정을 같은 키로 다시 보낸다. 저장된 409가 돌아오면 이 분쟁은 풀리지 않는다.
        resolve(disputeId, "BUYER_WON", 0, 1, "same-key").andExpect(status().isOk());
        assertThat(refundRepository.findByOrderId(orderId)).isPresent();
    }

    @Test
    @DisplayName("두 관리자가 같은 분쟁을 동시에 반대로 판정하면 하나만 되고, 환불과 정산이 함께 생기지 않는다")
    void opposingResolutionsHaveOneWinner() throws Exception {
        long disputeId = openAndGetId("OTHER");
        TestAdmins.grant(jdbcClient, OTHER_ADMIN);
        String otherAdminToken = tokenService.issueAccessToken(OTHER_ADMIN, Role.ADMIN);

        List<Integer> statuses = Contention.collide(jdbcClient, transactionManager, "order", orderId,
                () -> resolve(disputeId, "BUYER_WON", 0, 1).andReturn().getResponse().getStatus(),
                () -> resolve(disputeId, "SELLER_WON", 0, 1, "other-admin", otherAdminToken)
                        .andReturn().getResponse().getStatus());

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        boolean refunded = statuses.get(0) == 200;
        assertThat(refundRepository.findByOrderId(orderId).isPresent()).isEqualTo(refunded);
        assertThat(settlementRepository.findByOrderId(orderId).isPresent()).isEqualTo(!refunded);
        assertThat(orderRepository.findById(orderId).orElseThrow().getStatus())
                .isEqualTo(refunded ? OrderStatus.REFUND_PENDING : OrderStatus.CONFIRMED);
    }

    @Test
    @DisplayName("접수가 뒤에서 실패해 되돌아가면 저장한 증빙 파일도 지운다")
    void rolledBackDisputeLeavesNoEvidenceFile() {
        Path stored = transactionTemplate.execute(tx -> {
            try {
                mockMvc.perform(open(0, "OTHER").file(image("seat.jpg"))).andExpect(status().isCreated());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            Path file = evidenceStorage.resolve(
                    jdbcClient.sql("SELECT file_path FROM dispute_evidence").query(String.class).single());
            assertThat(file).exists();
            // 파일을 저장한 뒤 커밋까지 가지 못했다.
            tx.setRollbackOnly();
            return file;
        });

        assertThat(disputeRepository.findByOrderId(orderId)).isEmpty();
        assertThat(stored).doesNotExist();
    }

    // ---- 도우미 -----------------------------------------------------------

    private MockMultipartHttpServletRequestBuilder open(int version, String reason) {
        MockMultipartHttpServletRequestBuilder builder =
                multipart("/api/orders/" + orderId + "/disputes");
        builder.file(payload(version, reason));
        builder.header("Authorization", "Bearer " + buyerToken);
        return builder;
    }

    private long openAndGetId() throws Exception {
        return openAndGetId("OTHER");
    }

    private long openAndGetId(String reason) throws Exception {
        mockMvc.perform(open(0, reason).file(image("seat.jpg"))).andExpect(status().isCreated());
        return disputeRepository.findByOrderId(orderId).orElseThrow().getId();
    }

    private org.springframework.test.web.servlet.ResultActions resolve(
            long disputeId, String resolution, int version, int orderVersion) throws Exception {
        return resolve(disputeId, resolution, version, orderVersion, "resolve-" + System.nanoTime());
    }

    private org.springframework.test.web.servlet.ResultActions resolve(
            long disputeId, String resolution, int version, int orderVersion, String key) throws Exception {
        return resolve(disputeId, resolution, version, orderVersion, key, adminToken);
    }

    private org.springframework.test.web.servlet.ResultActions resolve(long disputeId, String resolution,
            int version, int orderVersion, String key, String token) throws Exception {
        return mockMvc.perform(post("/api/admin/disputes/" + disputeId + "/resolve")
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"version":%d,"orderVersion":%d,"resolution":"%s","note":"확인했습니다."}
                        """.formatted(version, orderVersion, resolution)));
    }


    private static MockMultipartFile payload(int version, String reason) {
        String json = """
                {"version":%d,"reason":"%s","description":"좌석이 안내와 달랐습니다."}
                """.formatted(version, reason);
        return new MockMultipartFile(
                "payload", "payload.json", MediaType.APPLICATION_JSON_VALUE,
                json.getBytes(StandardCharsets.UTF_8));
    }

    private static MockMultipartFile image(String name) {
        return new MockMultipartFile("evidence", name, "image/jpeg", Mp4Fixtures.jpeg());
    }

    private static MockMultipartFile video(String name, double seconds) {
        return new MockMultipartFile("evidence", name, "video/mp4", Mp4Fixtures.h264(seconds));
    }

    /** 주문을 확정 상태로 만든다. {@code transferred}면 정산 이체까지 나간 것으로 둔다. */
    private void confirmOrder(boolean transferred) {
        jdbcClient.sql("UPDATE `order` SET status = 'CONFIRMED', version = 1 WHERE id = :id")
                .param("id", orderId).update();
        long accountId = jdbcClient.sql("SELECT id FROM linked_account WHERE user_id = :id")
                .param("id", SELLER).query(Long.class).single();
        jdbcClient.sql("""
                        INSERT INTO settlement
                            (order_id, seller_id, linked_account_id, amount, provider_request_id,
                             institution_tx_id, provider_request_started_at, status, created_at, updated_at)
                        VALUES (:orderId, :sellerId, :accountId, :amount, UUID(), '00000000000000000001',
                                :startedAt, 'REQUESTED', NOW(6), NOW(6))
                        """)
                .param("orderId", orderId).param("sellerId", SELLER).param("accountId", accountId)
                .param("amount", TOTAL)
                .param("startedAt", transferred ? Utc.toDb(java.time.Instant.now()) : null)
                .update();
    }

    /**
     * 두 번째 OPEN 분쟁. 주문당 분쟁은 하나뿐이라({@code ESCROW-DISPUTE-004}) 매물과 주문도
     * 새로 만든다.
     */
    private long insertExtraOpenDispute() {
        long otherListing = insertListing(true);
        Payment payment = paymentRepository.saveAndFlush(Payment.forHuman(
                otherListing, BUYER, null, 105_000, 2, 3_000, "SHIPPING", 0, "dispute-test-2", null, null));
        long otherOrder = orderRepository.saveAndFlush(Order.paid(
                payment.getId(), otherListing, BUYER, null,
                105_000, 2, 3_000, TOTAL, "SHIPPING")).getId();
        jdbcClient.sql("UPDATE `order` SET status = 'DISPUTED' WHERE id = :id")
                .param("id", otherOrder).update();
        jdbcClient.sql("""
                        INSERT INTO dispute (order_id, reason, description, status, version, created_at, updated_at)
                        VALUES (:order, 'TICKET_NOT_DELIVERED', '두 번째 분쟁', 'OPEN', 0,
                                DATE_ADD(NOW(6), INTERVAL 1 SECOND), NOW(6))
                        """).param("order", otherOrder).update();
        return jdbcClient.sql("SELECT MAX(id) FROM dispute").query(Long.class).single();
    }

    private long insertOrder() {
        Payment payment = paymentRepository.saveAndFlush(Payment.forHuman(
                listingId, BUYER, null, 105_000, 2, 3_000, "SHIPPING", 0, "dispute-test", null, null));
        return orderRepository.saveAndFlush(Order.paid(
                payment.getId(), listingId, BUYER, null,
                105_000, 2, 3_000, TOTAL, "SHIPPING")).getId();
    }

    private long insertListing(boolean adjacent) {
        jdbcClient.sql("""
                        INSERT INTO listing
                            (seller_id, session_id, type, quantity, seat_type, seat_grade, floor,
                             zone, row_no, seat_numbers, seller_attested_adjacent, delivery,
                             price, face_value, status, created_at, updated_at)
                        VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1,
                                'A', '12', '[5,7]', :adjacent, '["SHIPPING"]',
                                105000, 105000, 'SOLD', NOW(6), NOW(6))
                        """)
                .param("seller", SELLER).param("session", SESSION).param("adjacent", adjacent).update();
        return jdbcClient.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }

    private void insertUser(long id, String email, String nickname) {
        jdbcClient.sql("""
                        INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                        VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                        """)
                .param("id", id).param("email", email).param("nickname", nickname).update();
    }

    private void insertVerifiedAccount(long userId) {
        jdbcClient.sql("""
                        INSERT INTO linked_account
                            (user_id, bank_code, account_no, holder_name, verified_at, created_at, updated_at)
                        VALUES (:id, '088', '1234567890123456', '판매자', NOW(6), NOW(6), NOW(6))
                        """)
                .param("id", userId).update();
    }
}
