package com.getit.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.getit.Contention;
import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.payment.Payment;
import com.getit.payment.PaymentRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 주문 하나를 두고 서로 다른 두 일이 같은 순간에 부딪힐 때({@code ESCROW-STATE-008}·{@code AP-ORDER-003}).
 *
 * <p>확정은 판매자에게 돈을 보내고 취소는 구매자에게 돈을 돌려준다. 둘이 함께 성립하면 같은 거래의 돈이 두 번 나간다.
 * 같은 상태에서 할 수 있는 일을 모두 짝지어 두 순서로 돌리고, 하나만 되는지와 돈이 나갈 근거가 하나뿐인지 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
        "getit.scheduling.enabled=false",
        "getit.evidence.root=${java.io.tmpdir}/getit-evidence-test"})
class OrderContentionTest {

    private static final long BUYER = 98201L;
    private static final long SELLER = 98202L;
    private static final long PERFORMANCE = 98221L;
    private static final long SESSION = 98231L;
    private static final int TOTAL = 213_000;

    private enum Rival {
        CONFIRM(OrderStatus.CONFIRMED), AUTO_CONFIRM(OrderStatus.CONFIRMED), CANCEL(OrderStatus.REFUND_PENDING),
        TICKET_SENT(OrderStatus.TICKET_SENT), TICKET_RECEIVED(OrderStatus.TICKET_SENT),
        OPEN_DISPUTE(OrderStatus.DISPUTED);

        private final OrderStatus result;

        Rival(OrderStatus result) {
            this.result = result;
        }
    }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcClient jdbc;
    @Autowired private JwtTokenService tokens;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private OrderRepository orders;
    @Autowired private PaymentRepository payments;
    @Autowired private AutoConfirmService autoConfirm;

    private long orderId;

    @BeforeEach
    void setUp() {
        for (long id : new long[] {BUYER, SELLER}) {
            jdbc.sql("""
                    INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                    VALUES (:id, :email, 'x', :nickname, NOW(6), NOW(6))
                    """).param("id", id).param("email", "order" + id + "@getit.test").param("nickname", "주문" + id).update();
        }
        jdbc.sql("""
                INSERT INTO linked_account
                    (user_id, bank_code, account_no, holder_name, verified_at, created_at, updated_at)
                VALUES (:id, '088', '1234567890123456', '판매자', NOW(6), NOW(6), NOW(6))
                """).param("id", SELLER).update();
        jdbc.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-ORDER-RACE', '주문 경합 공연', '2026-01-01', '2099-12-31', NOW(6), NOW(6))
                """).param("id", PERFORMANCE).update();
    }

    static Stream<Arguments> everyOrderedPair() {
        List<Arguments> pairs = new ArrayList<>();
        addPairs(pairs, OrderStatus.PAID, List.of(
                Rival.CANCEL, Rival.TICKET_SENT, Rival.TICKET_RECEIVED, Rival.AUTO_CONFIRM, Rival.OPEN_DISPUTE));
        addPairs(pairs, OrderStatus.TICKET_SENT, List.of(Rival.CONFIRM, Rival.AUTO_CONFIRM, Rival.OPEN_DISPUTE));
        return pairs.stream();
    }

    private static void addPairs(List<Arguments> pairs, OrderStatus from, List<Rival> rivals) {
        for (Rival first : rivals) {
            for (Rival second : rivals) {
                // 자동확정은 공연 시작 24시간 뒤부터, 분쟁 접수는 그 전까지라 둘은 만나지 않는다. 자동확정은 혼자 돈다.
                if (first == Rival.AUTO_CONFIRM && (second == Rival.AUTO_CONFIRM || second == Rival.OPEN_DISPUTE)
                        || first == Rival.OPEN_DISPUTE && second == Rival.AUTO_CONFIRM) {
                    continue;
                }
                pairs.add(Arguments.of(from, first, second));
            }
        }
    }

    @ParameterizedTest(name = "{0}: {1} ↔ {2}")
    @MethodSource("everyOrderedPair")
    @DisplayName("같은 주문에 두 일이 겹치면 하나만 되고, 돈이 나갈 근거도 하나뿐이다")
    void onlyOneOfTwoRivalsMovesTheOrder(OrderStatus from, Rival first, Rival second) throws Exception {
        orderId = newOrder(from, first == Rival.AUTO_CONFIRM || second == Rival.AUTO_CONFIRM);

        List<Boolean> won = Contention.collide(jdbc, transactionManager, "order", orderId,
                () -> act(first), () -> act(second));

        assertThat(won).as("둘 중 하나만 된다").containsExactlyInAnyOrder(true, false);
        Rival winner = won.get(0) ? first : second;
        Order order = orders.findById(orderId).orElseThrow();
        assertThat(order.getStatus()).isEqualTo(winner.result);
        assertThat(order.getVersion()).isEqualTo(1);
        assertThat(count("settlement")).isEqualTo(winner.result == OrderStatus.CONFIRMED ? 1 : 0);
        assertThat(count("refund")).isEqualTo(winner.result == OrderStatus.REFUND_PENDING ? 1 : 0);
        assertThat(count("cancellation_penalty")).isEqualTo(winner.result == OrderStatus.REFUND_PENDING ? 1 : 0);
        assertThat(count("dispute")).isEqualTo(winner.result == OrderStatus.DISPUTED ? 1 : 0);
    }

    // ---- 도우미 ----------------------------------------------------------------

    /** @return 이 일이 됐는지. 진 쪽은 409이고 자동확정은 물러난다 */
    private boolean act(Rival rival) throws Exception {
        return switch (rival) {
            case CONFIRM -> send(BUYER, post("/api/orders/{id}/confirm", orderId)
                    .header("Idempotency-Key", UUID.randomUUID().toString()).content("{\"version\":0}"));
            case CANCEL -> send(SELLER, post("/api/orders/{id}/cancel", orderId)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .content("{\"version\":0,\"reason\":\"좌석이 겹쳤습니다.\"}"));
            case TICKET_SENT -> send(SELLER, post("/api/orders/{id}/ticket-sent", orderId).content("{\"version\":0}"));
            case TICKET_RECEIVED ->
                    send(BUYER, post("/api/orders/{id}/ticket-received", orderId).content("{\"version\":0}"));
            case AUTO_CONFIRM -> {
                try {
                    yield autoConfirm.confirm(orderId);
                } catch (ConcurrencyFailureException e) {
                    // 스케줄러는 이 건을 건너뛰고 다음 주기에 다시 본다.
                    yield false;
                }
            }
            case OPEN_DISPUTE -> perform(BUYER, multipart("/api/orders/{id}/disputes", orderId)
                    .file(new MockMultipartFile("payload", "", MediaType.APPLICATION_JSON_VALUE, """
                            {"version":0,"reason":"OTHER","description":"안내와 다릅니다."}
                            """.getBytes(StandardCharsets.UTF_8))));
        };
    }

    private boolean send(long user, MockHttpServletRequestBuilder request) throws Exception {
        return perform(user, request.contentType(MediaType.APPLICATION_JSON));
    }

    private boolean perform(long user, AbstractMockHttpServletRequestBuilder<?> request) throws Exception {
        int status = mvc.perform(request.header("Authorization", "Bearer " + tokens.issueAccessToken(user, Role.USER)))
                .andReturn().getResponse().getStatus();
        assertThat(status).isIn(200, 201, 409);
        return status != 409;
    }

    private long newOrder(OrderStatus status, boolean pastAutoConfirm) {
        jdbc.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :performance, UTC_TIMESTAMP(6) + INTERVAL :hours HOUR, NOW(6))
                """).param("id", SESSION).param("performance", PERFORMANCE)
                .param("hours", pastAutoConfirm ? -48 : 72).update();
        jdbc.sql("""
                INSERT INTO listing (seller_id, session_id, type, quantity, seat_type, seat_grade, floor, zone, row_no,
                    seat_numbers, seller_attested_adjacent, delivery, price, face_value, status, created_at, updated_at)
                VALUES (:seller, :session, 'FIXED', 2, 'RESERVED', 'VIP', 1, 'A', '12', '[5,7]', TRUE, '["SHIPPING"]',
                        105000, 105000, 'SOLD', NOW(6), NOW(6))
                """).param("seller", SELLER).param("session", SESSION).update();
        long listingId = jdbc.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
        Payment payment = payments.saveAndFlush(Payment.forHuman(
                listingId, BUYER, null, 105_000, 2, 3_000, "SHIPPING", 0, "order-race", null, null));
        long id = orders.saveAndFlush(Order.paid(
                payment.getId(), listingId, BUYER, null, 105_000, 2, 3_000, TOTAL, "SHIPPING")).getId();
        jdbc.sql("UPDATE `order` SET status = :status WHERE id = :id")
                .param("status", status.name()).param("id", id).update();
        return id;
    }

    private int count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single();
    }
}
