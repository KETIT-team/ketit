package com.getit.purchase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mockingDetails;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.getit.Contention;
import com.getit.TestcontainersConfiguration;
import com.getit.agent.Agent;
import com.getit.agent.AgentRepository;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.contract.CardPaymentGateway;
import com.getit.contract.ChatRoomService;
import com.getit.contract.ProviderOutcome;
import com.getit.matching.ListingMatchingService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * 매물 하나를 두고 서로 다른 두 일이 같은 순간에 부딪힐 때({@code AP-MATCH-008}·{@code AP-PAY-003}).
 *
 * <p>구매·자동구매·숨김·가격 수정·제안 수락은 각자 다른 패키지에 있지만 모두 매물 행을 먼저 잠근다. 그래서 어떤 둘이
 * 겹쳐도 한 줄로 서고, 뒤에 선 쪽은 앞의 결과를 보고 물러난다. 한 쌍이라도 잠그지 않고 읽으면 숨긴 표가 팔리거나 같은
 * 표가 두 번 팔린다. 모든 쌍을 두 순서로 돌려 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class ListingContentionTest {

    private static final long SELLER = 98101L;
    private static final long BUYER = 98102L;
    private static final long AGENT_BUYER = 98103L;
    private static final long OFFER_BUYER = 98104L;
    private static final long CARD = 98111L;
    private static final long PERFORMANCE = 98121L;
    private static final long SESSION = 98131L;
    private static final long LISTING = 98141L;
    private static final int PRICE = 100_000;
    private static final int EDITED_PRICE = 90_000;
    private static final int OFFERED_PRICE = 80_000;

    /** 매물을 AVAILABLE에서 빼내거나 조건을 바꾸는 일 전부. */
    private enum Rival { BUY, AUTO_MATCH, HIDE, EDIT_PRICE, ACCEPT_OFFER }

    @Autowired private MockMvc mvc;
    @Autowired private JdbcClient jdbc;
    @Autowired private JwtTokenService tokens;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private AgentRepository agents;
    @Autowired private ListingMatchingService matching;

    @MockitoBean private CardPaymentGateway gateway;
    @MockitoBean private ChatRoomService chat;

    private long offerId;

    @BeforeEach
    void setUp() {
        for (long id : new long[] {SELLER, BUYER, AGENT_BUYER, OFFER_BUYER}) {
            jdbc.sql("""
                    INSERT INTO `user` (id, email, password_hash, nickname, created_at, updated_at)
                    VALUES (:id, :email, 'x', :nickname, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                    """).param("id", id).param("email", "contend" + id + "@getit.test").param("nickname", "경합" + id).update();
        }
        jdbc.sql("""
                INSERT INTO payment_method
                    (id, user_id, billing_key, issuer_code, masked_number, alias, status, created_at, updated_at)
                VALUES (:id, :user, 'bk-contend', 'SHINHAN', '100576******8098', '카드', 'ACTIVE',
                        UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """).param("id", CARD).param("user", AGENT_BUYER).update();
        jdbc.sql("""
                INSERT INTO performance (id, kopis_id, title, starts_on, ends_on, created_at, updated_at)
                VALUES (:id, 'PF-CONTEND', '경합 공연', '2026-01-01', '2099-12-31', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """).param("id", PERFORMANCE).update();
        jdbc.sql("""
                INSERT INTO performance_session (id, performance_id, starts_at, created_at)
                VALUES (:id, :performance, '2099-09-20 10:00:00', UTC_TIMESTAMP(6))
                """).param("id", SESSION).param("performance", PERFORMANCE).update();
        jdbc.sql("""
                INSERT INTO listing (id, seller_id, session_id, type, quantity, seat_type, seat_grade, floor, zone, row_no,
                    seat_numbers, seller_attested_adjacent, delivery, price, face_value, negotiable, status, version,
                    created_at, updated_at)
                VALUES (:id, :seller, :session, 'NORMAL', 1, 'RESERVED', 'VIP', 1, 'A', '12', '[8]', FALSE, '["PIN"]',
                        :price, :price, TRUE, 'AVAILABLE', 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """).param("id", LISTING).param("seller", SELLER).param("session", SESSION).param("price", PRICE).update();
        jdbc.sql("""
                INSERT INTO price_offer (listing_id, buyer_id, offered_price, status, created_at, updated_at)
                VALUES (:listing, :buyer, :price, 'PENDING', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """).param("listing", LISTING).param("buyer", OFFER_BUYER).param("price", OFFERED_PRICE).update();
        offerId = jdbc.sql("SELECT MAX(id) FROM price_offer").query(Long.class).single();

        var approved = new CardPaymentGateway.CardApproval(ProviderOutcome.SUCCEEDED, "pk-contend");
        given(gateway.confirm(anyString(), anyString(), anyString(), anyInt())).willReturn(approved);
        given(gateway.approve(anyString(), anyString(), anyString(), anyString(), anyInt())).willReturn(approved);
    }

    static Stream<Arguments> everyOrderedPair() {
        return Arrays.stream(Rival.values()).flatMap(first -> Arrays.stream(Rival.values())
                .filter(second -> second != first).map(second -> Arguments.of(first, second)));
    }

    @ParameterizedTest(name = "{0} ↔ {1}")
    @MethodSource("everyOrderedPair")
    @DisplayName("같은 매물을 두고 두 일이 겹치면 하나만 되고, 매물·주문·결제·제안이 서로 맞는다")
    void onlyOneOfTwoRivalsTakesTheListing(Rival first, Rival second) throws Exception {
        if (first == Rival.AUTO_MATCH || second == Rival.AUTO_MATCH) {
            insertAgent();
        }

        List<Integer> statuses = collide(() -> act(first), () -> act(second));

        Outcome after = outcome();
        // 카드에 나간 승인, 결제, 주문이 늘 같은 수이고 많아야 하나다.
        assertThat(after.orders()).isLessThanOrEqualTo(1);
        assertThat(after.payments()).isEqualTo(after.orders());
        assertThat(approvalsSent()).isEqualTo(after.orders());
        switch (after.status()) {
            case "SOLD" -> {
                assertThat(after.orders()).isEqualTo(1);
                assertThat(after.hidden()).isFalse();
                // 판매자가 값을 먼저 바꿨으면 바뀐 값으로만 팔린다.
                assertThat(after.paidUnitPrice()).isEqualTo(after.price());
                assertThat(after.offer()).isEqualTo("REJECTED");
            }
            case "RESERVED" -> {
                assertThat(after.orders()).isZero();
                assertThat(after.hidden()).isFalse();
                assertThat(after.offer()).isEqualTo("ACCEPTED");
            }
            case "AVAILABLE" -> {
                assertThat(after.orders()).isZero();
                assertThat(after.offer()).isEqualTo(after.hidden() ? "REJECTED" : "PENDING");
            }
            default -> throw new AssertionError("끝난 뒤에 남으면 안 되는 상태다: " + after);
        }

        List<Integer> answered = statuses.stream().filter(status -> status != 0).toList();
        // 진 쪽은 409다. 숨긴 매물은 없는 매물로 답하므로 404다(listing-api §3).
        assertThat(answered).allMatch(
                status -> status / 100 == 2 || status == 409 || (status == 404 && after.hidden()));
        long won = answered.stream().filter(status -> status / 100 == 2).count();
        if (answered.size() == 2) {
            assertThat(won).as("사람이 낸 두 요청 가운데 하나만 된다: %s, %s", statuses, after).isEqualTo(1);
        } else if (first != Rival.EDIT_PRICE && second != Rival.EDIT_PRICE) {
            // 자동구매가 샀으면 상대는 409, 상대가 이겼으면 자동구매는 사지 않았다.
            assertThat(won).isEqualTo(boughtByAgent() ? 0 : 1);
        }
    }

    /** 수락된 제안을 두 기기에서 동시에 결제한다. 요청 식별자가 달라 멱등 재생이 막아 주지 않는다. */
    @Test
    @DisplayName("수락된 제안을 동시에 두 번 결제해도 승인과 주문은 하나다 (OFFER-RESV-005)")
    void acceptedOfferIsPaidOnce() throws Exception {
        assertThat(act(Rival.ACCEPT_OFFER)).isEqualTo(200);

        List<Integer> statuses = collide(this::payOffer, this::payOffer);

        assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        assertThat(approvalsSent()).isEqualTo(1);
        assertThat(outcome().orders()).isEqualTo(1);
        assertThat(outcome().paidUnitPrice()).isEqualTo(OFFERED_PRICE);
        assertThat(outcome().offer()).isEqualTo("PAID");
    }

    // ---- 도우미 ----------------------------------------------------------------

    private List<Integer> collide(Callable<Integer> first, Callable<Integer> second) throws Exception {
        return Contention.collide(jdbc, transactionManager, "listing", LISTING, first, second);
    }

    /** @return HTTP 상태. 사람이 낸 요청이 아닌 자동구매 매칭은 0 */
    private int act(Rival rival) throws Exception {
        return switch (rival) {
            case BUY -> send(BUYER, post("/api/listings/{id}/purchase", LISTING)
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .content("""
                            {"paymentKey":"pk-widget","amount":%d,"deliveryMethod":"PIN","expectedUnitPrice":%d,"pointsUsed":0}
                            """.formatted(PRICE, PRICE)));
            case AUTO_MATCH -> {
                matching.matchForListing(LISTING);
                yield 0;
            }
            case HIDE -> send(SELLER, post("/api/listings/{id}/hide", LISTING).content("{\"version\":0}"));
            case EDIT_PRICE -> send(SELLER, patch("/api/listings/{id}", LISTING)
                    .content("{\"version\":0,\"price\":%d}".formatted(EDITED_PRICE)));
            case ACCEPT_OFFER -> send(SELLER, post("/api/price-offers/{id}/accept", offerId)
                    .content("{\"listingVersion\":0}"));
        };
    }

    private int payOffer() throws Exception {
        return send(OFFER_BUYER, post("/api/price-offers/{id}/purchase", offerId)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .content("""
                        {"paymentKey":"pk-widget","amount":%d,"deliveryMethod":"PIN","pointsUsed":0}
                        """.formatted(OFFERED_PRICE)));
    }

    private int send(long user, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + tokens.issueAccessToken(user, Role.USER))
                .contentType(MediaType.APPLICATION_JSON)).andReturn().getResponse().getStatus();
    }

    private long approvalsSent() {
        return mockingDetails(gateway).getInvocations().stream()
                .map(invocation -> invocation.getMethod().getName())
                .filter(name -> name.equals("confirm") || name.equals("approve")).count();
    }

    private boolean boughtByAgent() {
        return jdbc.sql("SELECT COUNT(*) FROM payment WHERE agent_id IS NOT NULL").query(Integer.class).single() == 1;
    }

    private record Outcome(String status, boolean hidden, int price, int orders, int payments, Integer paidUnitPrice,
            String offer) { }

    private Outcome outcome() {
        return jdbc.sql("""
                        SELECT l.status, l.deleted_at IS NOT NULL AS hidden, l.price,
                               (SELECT COUNT(*) FROM `order`) AS orders, (SELECT COUNT(*) FROM payment) AS payments,
                               (SELECT MAX(unit_price) FROM payment) AS paid,
                               (SELECT status FROM price_offer WHERE id = :offer) AS offer
                        FROM listing l WHERE l.id = :id
                        """).param("offer", offerId).param("id", LISTING)
                .query((rs, n) -> new Outcome(rs.getString("status"), rs.getBoolean("hidden"), rs.getInt("price"),
                        rs.getInt("orders"), rs.getInt("payments"), rs.getObject("paid", Integer.class), rs.getString("offer")))
                .single();
    }

    private void insertAgent() {
        agents.saveAndFlush(Agent.register(
                AGENT_BUYER, CARD, PERFORMANCE, null, PRICE, 1,
                null, List.of(), null, null, List.of(), null, null, null, null, false, List.of(), null,
                Instant.now().plus(3, ChronoUnit.HOURS)));
    }
}
