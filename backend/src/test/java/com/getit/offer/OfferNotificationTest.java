package com.getit.offer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.matching.ListingMatchingService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * 가격제안 알림. 정본은 {@code OFFER-OFFER-014}이고 인수조건은 AC-OFFER-OFFER-014다.
 *
 * <p><b>판매자의 문자를 켜 두고 시작한다.</b> 끈 채로 "SMS 줄 0건"을 단정하면 규칙이 아니라
 * 기본값을 확인하는 테스트가 된다 — 나중에 누가 {@code notifyPush}를 {@code notify}로 바꿔도
 * 통과한다. 켜 둔 회원에게도 나가지 않는 것이 이 규칙이다.
 *
 * <p>VAPID 키를 채우는 이유는 키가 없으면 {@code WebPushChannel} 빈 자체가 없어 대기줄 줄이
 * 아예 만들어지지 않기 때문이다. 그러면 "푸시로 나간다"가 아니라 "아무 일도 없었다"를
 * 통과시킨다. 키는 폐기된 검증용 쌍이며 실제 구독을 만들 수 없다.
 *
 * <p>클래스에 {@code @Transactional}을 붙이지 않는다. 롤백이 알림까지 되돌리는지를 봐야 하는데,
 * 테스트가 트랜잭션을 들고 있으면 그 경계를 관찰할 수 없다.
 */
@SpringBootTest(properties = {
        "getit.scheduling.enabled=false",
        "getit.push.vapid.public-key=BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo",
        "getit.push.vapid.private-key=0_VWi7SefKJPtV9Vl5FzQCGgKL9Gx9u0QBl1F5GUES4",
        "getit.push.vapid.subject=https://j15b105.p.ssafy.io"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OfferNotificationTest {

    private static final long SELLER = 59101, BUYER_A = 59102, BUYER_B = 59103;
    private static final long LISTING = 59101;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired JwtTokenService tokens;
    @Autowired ObjectMapper mapper;
    @Autowired OfferService service;
    @Autowired PlatformTransactionManager transactions;
    @MockitoBean ListingMatchingService matching;
    @MockitoBean OfferEventPublisher publisher;

    @BeforeEach
    void fixtures() {
        for (String table : List.of("notification_delivery", "notification", "push_subscription",
                "notification_channel_setting", "price_offer", "listing", "performance_session",
                "performance", "`user`")) {
            jdbc.sql("DELETE FROM " + table).update();
        }
        for (long id : List.of(SELLER, BUYER_A, BUYER_B)) {
            jdbc.sql("""
                    INSERT INTO `user`(id,email,password_hash,nickname,review_score,phone_number,
                        phone_verified_at,created_at,updated_at)
                    VALUES(:id,:email,'x',:nick,4.20,:phone,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                    """).param("id", id).param("email", "offernotify" + id + "@example.test")
                    .param("nick", "사용자" + id).param("phone", "0105555" + id).update();
            jdbc.sql("""
                    INSERT INTO push_subscription(user_id,endpoint,p256dh,auth,created_at)
                    VALUES(:id,:endpoint,'p256dh-value','auth-value',UTC_TIMESTAMP(6))
                    """).param("id", id).param("endpoint", "https://push.test/endpoint/" + id).update();
        }
        // 판매자는 문자를 켜 두었다. 그래도 제안 알림은 문자로 나가지 않아야 한다.
        jdbc.sql("""
                INSERT INTO notification_channel_setting(user_id,channel,enabled,updated_at)
                VALUES(:id,'SMS',TRUE,UTC_TIMESTAMP(6))
                """).param("id", SELLER).update();
        jdbc.sql("""
                INSERT INTO performance(id,kopis_id,title,venue_name,starts_on,ends_on,created_at,updated_at)
                VALUES(59101,'OFFERNOTIFY','공연','공연장','2026-01-01','2099-12-31',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance_session(id,performance_id,starts_at,created_at)
                VALUES(59101,59101,'2099-09-20 10:00:00',UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                  seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,
                  created_at,updated_at)
                VALUES (:id,:seller,59101,'NORMAL',1,'RESERVED','VIP',1,'A','12','[8]',FALSE,'["PIN"]',100000,100000,
                  TRUE,'AVAILABLE',0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                """).param("id", LISTING).param("seller", SELLER).update();
    }

    @Test
    @DisplayName("제안이 도착하면 판매자에게만, 문자가 아니라 웹 푸시로 알린다")
    void creationNotifiesTheSellerByPushOnly() throws Exception {
        offer(BUYER_A, 90000);

        var row = notification(SELLER);
        assertThat(row).containsEntry("type", "OFFER_RECEIVED")
                .containsEntry("title", "새 가격제안이 도착했습니다");
        assertThat((String) row.get("body")).contains("90,000원");
        assertThat(deliveries(SELLER, "WEB_PUSH")).isEqualTo(1);
        // 판매자가 문자를 켜 두었는데도 줄이 없어야 한다. 여기가 이 규칙의 핵심이다.
        assertThat(deliveries(SELLER, "SMS")).isZero();
        // 보낸 사람에게는 가지 않는다.
        assertThat(notifications(BUYER_A)).isZero();
    }

    @Test
    @DisplayName("제안 도착 알림은 그 매물의 제안 화면을 판매자 관점으로 여는 경로를 싣는다")
    void receivedNotificationCarriesTheListingOffersPath() throws Exception {
        long offerId = offer(BUYER_A, 90000);

        // refId는 제안 번호라 화면이 매물을 알 수 없다. 경로가 없으면 이 알림은 갈 곳이 없다.
        mvc.perform(get("/api/notifications").header("Authorization", bearer(SELLER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].type").value("OFFER_RECEIVED"))
                .andExpect(jsonPath("$.items[0].refId").value(offerId))
                // 역할이 없으면 화면은 구매자 관점으로 열려 "아직 가격제안이 없어요"를 보인다.
                .andExpect(jsonPath("$.items[0].path").value("/tickets/" + LISTING + "/offers?role=SELLER"));
        // 푸시 클릭 대상과 알림함 경로가 같다.
        assertThat(jdbc.sql("SELECT path FROM notification_delivery WHERE user_id = :id")
                .param("id", SELLER).query(String.class).single())
                .isEqualTo("/tickets/" + LISTING + "/offers?role=SELLER");
    }

    @Test
    @DisplayName("수락하면 구매자에게 결제 시한과 함께 알리고, 함께 거절된 제안의 구매자에게도 알린다")
    void acceptanceNotifiesTheBuyerWithTheDeadlineAndEveryRejectedBuyer() throws Exception {
        long accepted = offer(BUYER_A, 90000);
        offer(BUYER_B, 80000);
        jdbc.sql("DELETE FROM notification_delivery").update();
        jdbc.sql("DELETE FROM notification").update();

        mvc.perform(post("/api/price-offers/" + accepted + "/accept")
                        .header("Authorization", bearer(SELLER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"listingVersion\":0}"))
                .andExpect(status().isOk());

        var acceptedRow = notification(BUYER_A);
        assertThat(acceptedRow).containsEntry("type", "OFFER_ACCEPTED")
                .containsEntry("title", "가격제안이 수락되었습니다");
        // 시한을 본문에 적지 않으면 알림을 받고도 10분을 놓친다(OFFER-RESV-003).
        assertThat((String) acceptedRow.get("body"))
                .contains(OfferService.RESERVATION.toMinutes() + "분");

        // 수락은 나머지 PENDING을 함께 거절한다(OFFER-OFFER-009). 그 구매자도 알아야 한다.
        assertThat(notification(BUYER_B)).containsEntry("type", "OFFER_REJECTED");

        assertThat(deliveries(BUYER_A, "WEB_PUSH")).isEqualTo(1);
        assertThat(deliveries(BUYER_B, "WEB_PUSH")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_delivery WHERE channel='SMS'")
                .query(Long.class).single()).isZero();
    }

    @Test
    @DisplayName("판매자가 직접 거절해도 구매자에게 알린다")
    void rejectionNotifiesTheBuyer() throws Exception {
        long offerId = offer(BUYER_A, 90000);
        jdbc.sql("DELETE FROM notification").update();
        jdbc.sql("DELETE FROM notification_delivery").update();

        mvc.perform(post("/api/price-offers/" + offerId + "/reject").header("Authorization", bearer(SELLER)))
                .andExpect(status().isOk());

        assertThat(notification(BUYER_A)).containsEntry("type", "OFFER_REJECTED");
        assertThat(deliveries(BUYER_A, "WEB_PUSH")).isEqualTo(1);
    }

    @Test
    @DisplayName("롤백된 제안은 알림도 대기줄 줄도 남기지 않는다")
    void rollbackLeavesNoNotification() {
        var tx = new TransactionTemplate(transactions);
        try {
            tx.executeWithoutResult(status -> {
                service.create(BUYER_A, body(90000), java.time.Instant.now());
                throw new IllegalStateException("rollback");
            });
        } catch (IllegalStateException expected) {
            // 의도한 롤백이다.
        }

        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_delivery").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_offer").query(Long.class).single()).isZero();
    }

    // ---- 도우미 ---------------------------------------------------------

    private long offer(long buyer, int price) throws Exception {
        String response = mvc.perform(post("/api/price-offers").header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"listingId\":" + LISTING + ",\"offeredPrice\":" + price + "}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("priceOfferId").asLong();
    }

    private tools.jackson.databind.JsonNode body(int price) {
        return mapper.valueToTree(Map.of("listingId", LISTING, "offeredPrice", price));
    }

    private Map<String, Object> notification(long userId) {
        return jdbc.sql("SELECT type, title, body, ref_id FROM notification WHERE user_id = :id")
                .param("id", userId)
                .query((rs, row) -> Map.<String, Object>of(
                        "type", rs.getString("type"),
                        "title", rs.getString("title"),
                        "body", rs.getString("body"),
                        "refId", rs.getLong("ref_id")))
                .single();
    }

    private long notifications(long userId) {
        return jdbc.sql("SELECT COUNT(*) FROM notification WHERE user_id = :id")
                .param("id", userId).query(Long.class).single();
    }

    private long deliveries(long userId, String channel) {
        return jdbc.sql("SELECT COUNT(*) FROM notification_delivery WHERE user_id = :id AND channel = :channel")
                .param("id", userId).param("channel", channel).query(Long.class).single();
    }

    private String bearer(long user) {
        return "Bearer " + tokens.issueAccessToken(user, Role.USER);
    }
}
