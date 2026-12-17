package com.getit.chat;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.getit.TestcontainersConfiguration;
import com.getit.common.error.ApiException;
import com.getit.common.security.*;
import com.getit.contract.ChatRoomService;
import com.getit.order.Order;
import com.getit.order.OrderRepository;
import com.getit.payment.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.*;

// WebSocket 전송 로그는 websocketAuthenticates…가 간헐적으로 ERROR 프레임을 못 받는 원인을 남기려고
// 켠다(S15P21B105-268). 실패 때 "서버가 ERROR를 못 보냈다"(Failed to send STOMP ERROR)와
// "다른 전송이 진행 중이라 버퍼에 남았다"(Another send already in progress)가 이 클래스 로그에 찍힌다.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"getit.scheduling.enabled=false",
                "app.chat.heartbeat=PT0.5S",
                "logging.level.org.springframework.web.socket.messaging.StompSubProtocolHandler=DEBUG",
                "logging.level.org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator=TRACE"})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ChatApiTest {
    static final long BUYER = 5801, SELLER = 5802, OUTSIDER = 5803;
    static final byte[] PNG = {(byte) 137,80,78,71,13,10,26,10,1};
    static final Path IMAGE_DIR = tempDirectory();
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.chat.image-dir", () -> IMAGE_DIR.toString());
    }
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired JwtTokenService tokens;
    @Autowired ChatRoomService opening;
    @Autowired ChatService service;
    @Autowired PaymentRepository payments;
    @Autowired OrderRepository orders;
    @Autowired PaymentFinalizer finalizer;
    @Autowired PlatformTransactionManager transactions;
    @org.springframework.boot.test.web.server.LocalServerPort int port;
    @Autowired org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler broker;
    @Autowired ChatRoomPresenceRegistry presence;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean ChatImageStorage storage;
    long listingId, orderId, roomId;
    String buyer, seller, outsider, admin;

    @BeforeEach
    void setup() throws Exception {
        for (String table : List.of("admin_dispute_chat_audit", "dispute_evidence", "dispute", "notification_delivery", "notification", "chat_message_image", "chat_message", "chat_room", "`order`", "payment",
                "listing", "performance_session", "performance", "`user`")) {
            jdbc.sql("DELETE FROM " + table).update();
        }
        removeTestFiles();
        for (long id : List.of(BUYER, SELLER, OUTSIDER)) {
            jdbc.sql("""
                    INSERT INTO `user` (id,email,password_hash,nickname,created_at,updated_at)
                    VALUES (:id,:email,'unused',:nickname,NOW(6),NOW(6))
                    """).param("id", id).param("email", id + "@chat.test")
                    .param("nickname", "사용자" + id).update();
        }
        jdbc.sql("""
                INSERT INTO performance(id,kopis_id,title,starts_on,ends_on,created_at,updated_at)
                VALUES (5801,'PF-CHAT','채팅 공연','2026-09-01','2026-12-31',NOW(6),NOW(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance_session(id,performance_id,starts_at,created_at)
                VALUES (5801,5801,'2026-10-01 09:00:00',NOW(6))
                """).update();
        listingId = listing("NORMAL", BUYER);
        orderId = order(listingId);
        roomId = tx().execute(status -> opening.openForOrder(orderId, listingId, BUYER));
        buyer = tokens.issueAccessToken(BUYER, Role.USER);
        seller = tokens.issueAccessToken(SELLER, Role.USER);
        outsider = tokens.issueAccessToken(OUTSIDER, Role.USER);
        admin = tokens.issueAccessToken(OUTSIDER, Role.ADMIN);
    }

    @Test
    void messageCreatesInAppNotificationForCounterpartOnlyWithoutPushSubscription() throws Exception {
        send(buyer, "{\"type\":\"TEXT\",\"text\":\"티켓 전달 장소를 확인해 주세요\"}")
                .andExpect(status().isCreated());

        var notification = jdbc.sql("""
                SELECT user_id, type, ref_id, title, body FROM notification
                WHERE type = 'CHAT_MESSAGE_RECEIVED'
                """).query((rs, row) -> Map.of(
                        "userId", rs.getLong("user_id"),
                        "type", rs.getString("type"),
                        "refId", rs.getLong("ref_id"),
                        "title", rs.getString("title"),
                        "body", rs.getString("body"))).single();
        assertThat(notification).containsEntry("userId", SELLER)
                .containsEntry("refId", roomId)
                .containsEntry("title", "사용자" + BUYER + "님의 새 메시지")
                .containsEntry("body", "티켓 전달 장소를 확인해 주세요");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_delivery WHERE user_id=:id")
                .param("id", SELLER).query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification WHERE user_id=:id")
                .param("id", BUYER).query(Long.class).single()).isZero();
    }

    /**
     * 방을 보고 있는 사람에게는 알리지 않는다({@code OFFER-CHAT-012}). WebSocket이 이미
     * 전달했으므로 폰이 한 번 더 울릴 이유가 없다.
     *
     * <p>구독을 끊은 뒤 같은 방에 온 메시지는 다시 알린다 — 표가 닫히는 경로가 새면 그 회원은
     * 영영 "보고 있다"로 남아 알림이 조용히 멈춘다. 그래서 두 구간을 한 테스트에서 본다.
     */
    @Test
    void watchingTheRoomSuppressesTheNotificationAndLeavingRestoresIt() throws Exception {
        try (var socket = new RawStompClient(port)) {
            socket.connect(seller);
            socket.await("CONNECTED");
            socket.send("SUBSCRIBE\nid:presence\ndestination:/sub/chat-rooms/" + roomId + "\n\n");
            awaitSubscription();
            awaitViewing(true);

            send(buyer, "{\"type\":\"TEXT\",\"text\":\"보고 있는 동안\"}").andExpect(status().isCreated());
            socket.await("MESSAGE");

            assertThat(chatNotifications()).isZero();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_delivery").query(Long.class).single()).isZero();
        }
        awaitViewing(false);

        send(buyer, "{\"type\":\"TEXT\",\"text\":\"나간 뒤\"}").andExpect(status().isCreated());

        assertThat(chatNotifications()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT body FROM notification WHERE type='CHAT_MESSAGE_RECEIVED'")
                .query(String.class).single()).isEqualTo("나간 뒤");
    }

    /**
     * 휴대폰이 터널에 들어가면 끊겼다는 신호도 오지 않는다. 알아채지 못하면 그 사람은 계속 "보고 있다"로 남고
     * 새 메시지 푸시가 나가지 않는다({@code OFFER-CHAT-012}).
     */
    @Test
    void silentlyLostConnectionStopsCountingAsWatching() throws Exception {
        try (var socket = new RawStompClient(port)) {
            socket.connect(seller, 500);
            socket.await("CONNECTED");
            socket.send("SUBSCRIBE\nid:lost\ndestination:/sub/chat-rooms/" + roomId + "\n\n");
            awaitViewing(true);

            socket.freeze();
            awaitViewing(false);

            send(buyer, "{\"type\":\"TEXT\",\"text\":\"끊긴 뒤\"}").andExpect(status().isCreated());
            assertThat(chatNotifications()).isEqualTo(1);
        }
    }

    @Test
    void quietButAliveConnectionKeepsWatching() throws Exception {
        try (var socket = new RawStompClient(port)) {
            socket.connect(seller, 500);
            assertThat(socket.await("CONNECTED")).contains("heart-beat:500,500");
            socket.send("SUBSCRIBE\nid:alive\ndestination:/sub/chat-rooms/" + roomId + "\n\n");
            awaitViewing(true);

            // 확인 신호 세 번 치(1.5초)보다 오래 신호만 보낸다.
            for (int i = 0; i < 12; i++) {
                Thread.sleep(250);
                socket.sendHeartbeat();
            }

            assertThat(presence.isViewing(roomId, SELLER)).isTrue();
            assertThat(socket.closed).isNotDone();
        }
    }

    /** 화면은 이 문구로 "권한 없음"과 "확인 신호가 늦어 끊김"을 구분해 뒤의 것만 다시 연결한다(offer-chat-api.md §5.1). */
    @Test
    void heartbeatTimeoutTellsClientWhyItClosed() throws Exception {
        try (var socket = new RawStompClient(port)) {
            socket.connect(seller, 500);
            socket.await("CONNECTED");

            assertThat(socket.await("ERROR")).contains("message:Session closed.");
            socket.closed.get(10, TimeUnit.SECONDS);
        }
    }

    /**
     * 방을 읽으면 읽은 데까지의 그 방 채팅 알림도 읽음이 된다({@code OFFER-CHAT-013}). 헤더 종의
     * 빨간 점이 이미 읽은 대화 때문에 남지 않게 한다.
     *
     * <p>아직 안 본 메시지의 알림, 다른 방의 채팅 알림, 같은 ref_id의 거래 알림, 이미 읽은 알림의
     * 처음 읽은 시각은 건드리지 않는다.
     */
    @Test
    void readingTheRoomMarksItsChatNotificationsReadUpToTheMarker() throws Exception {
        long first = sendText("첫째");
        long second = sendText("둘째");
        sendText("셋째");
        long otherRoomChat = insertNotification(SELLER, "CHAT_MESSAGE_RECEIVED", roomId + 1000, null);
        long sameRefOrder = insertNotification(SELLER, "ORDER_PAID", roomId, null);
        long alreadyRead = jdbc.sql("SELECT id FROM notification WHERE user_id=:u AND body='첫째'")
                .param("u", SELLER).query(Long.class).single();
        jdbc.sql("UPDATE notification SET read_at='2026-09-01 00:00:00.000000' WHERE id=:id")
                .param("id", alreadyRead).update();

        read(seller, second).andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(1));

        assertThat(unreadChatBodies(SELLER)).containsExactly("셋째");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification WHERE id=:id AND read_at='2026-09-01 00:00:00'")
                .param("id", alreadyRead).query(Long.class).single()).as("처음 읽은 시각 유지").isOne();

        read(seller, first).andExpect(status().isOk()).andExpect(jsonPath("$.lastReadMessageId").value(second));
        assertThat(unreadChatBodies(SELLER)).containsExactly("셋째");

        mvc.perform(get("/api/chat-rooms/" + roomId + "/messages").header("Authorization", bearer(seller)))
                .andExpect(status().isOk());
        assertThat(unreadChatBodies(SELLER)).as("조회는 읽음이 아니다").containsExactly("셋째");

        long third = jdbc.sql("SELECT MAX(id) FROM chat_message WHERE room_id=:r").param("r", roomId)
                .query(Long.class).single();
        read(seller, third).andExpect(status().isOk()).andExpect(jsonPath("$.unreadCount").value(0));

        assertThat(unreadChatBodies(SELLER)).isEmpty();
        assertThat(jdbc.sql("SELECT id FROM notification WHERE user_id=:u AND read_at IS NULL ORDER BY id")
                .param("u", SELLER).query(Long.class).list()).containsExactly(otherRoomChat, sameRefOrder);
        mvc.perform(get("/api/notifications").header("Authorization", bearer(seller)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unreadChatCount").value(1));
    }

    private List<String> unreadChatBodies(long userId) {
        return jdbc.sql("""
                SELECT body FROM notification
                WHERE user_id=:u AND type='CHAT_MESSAGE_RECEIVED' AND ref_id=:r AND read_at IS NULL
                ORDER BY id
                """).param("u", userId).param("r", roomId).query(String.class).list();
    }

    private long insertNotification(long userId, String type, long refId, String readAt) {
        jdbc.sql("""
                INSERT INTO notification(user_id,type,ref_id,title,body,read_at,created_at)
                VALUES (:u,:t,:r,'제목','본문',:readAt,NOW(6))
                """).param("u", userId).param("t", type).param("r", refId).param("readAt", readAt).update();
        return jdbc.sql("SELECT MAX(id) FROM notification").query(Long.class).single();
    }

    private long chatNotifications() {
        return jdbc.sql("SELECT COUNT(*) FROM notification WHERE type = 'CHAT_MESSAGE_RECEIVED'")
                .query(Long.class).single();
    }

    /** 구독·해지 이벤트는 전송 스레드 밖에서 처리된다. 표가 따라올 때까지 기다린다. */
    private void awaitViewing(boolean expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (presence.isViewing(roomId, SELLER) != expected) {
            if (System.nanoTime() > deadline) { throw new AssertionError("접속 표가 " + expected + "가 되지 않았습니다."); }
            Thread.sleep(20);
        }
    }

    @Test
    void orderCreationJoinsTransactionIsUniqueAndRollsBack() {
        assertThat(opening).isInstanceOf(OrderChatRoomService.class);
        Long duplicate = tx().execute(status -> opening.openForOrder(orderId, listingId, BUYER));
        assertThat(duplicate).isEqualTo(roomId);
        long another = listing("NORMAL", BUYER);
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> {
            long createdOrder = order(another);
            opening.openForOrder(createdOrder, another, BUYER);
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_room").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM `order`").query(Long.class).single()).isEqualTo(1);
        assertThatThrownBy(() -> opening.openForOrder(orderId, listingId, BUYER))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    @Test
    void emptyRoomRolePriceAndNoReadSideEffects() throws Exception {
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(buyer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].lastMessage").isEmpty())
                .andExpect(jsonPath("$.items[0].myRole").value("BUYER"))
                .andExpect(jsonPath("$.items[0].orderId").value(orderId))
                .andExpect(jsonPath("$.items[0].counterpartReviewScore").isEmpty())
                // 목록 한 줄에 상대 닉네임과 나란히 놓을 제목은 합성 문자열이 아니라 이 필드가 준다.
                .andExpect(jsonPath("$.items[0].performanceTitle").value("채팅 공연"))
                .andExpect(jsonPath("$.items[0].listingTitleSummary").value("채팅 공연 2매 · 지정석 VIP"));
        mvc.perform(get("/api/chat-rooms").param("role","SELLER").header("Authorization",bearer(buyer)))
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/chat-rooms/" + roomId).header("Authorization",bearer(seller)))
                .andExpect(jsonPath("$.myRole").value("SELLER")).andExpect(jsonPath("$.unitPrice").value(100000))
                .andExpect(jsonPath("$.myLastReadMessageId").isEmpty());
        jdbc.sql("UPDATE listing SET type='DUTCH',price=NULL WHERE id=:id").param("id", listingId).update();
        mvc.perform(get("/api/chat-rooms/" + roomId).header("Authorization",bearer(seller)))
                .andExpect(jsonPath("$.unitPrice").value(90000)).andExpect(jsonPath("$.listingType").value("DUTCH"));
    }

    @Test
    void counterpartImageUrlShowsTheirsOnlyNeverMine() throws Exception {
        String sellerImageKey = UUID.randomUUID().toString();
        String buyerImageKey = UUID.randomUUID().toString();
        jdbc.sql("UPDATE `user` SET profile_image_key=:key WHERE id=:id")
                .param("key", sellerImageKey).param("id", SELLER).update();
        jdbc.sql("UPDATE `user` SET profile_image_key=:key WHERE id=:id")
                .param("key", buyerImageKey).param("id", BUYER).update();

        // 구매자가 보는 목록·상세에는 판매자(상대) 사진만, 내 사진은 어디에도 없다.
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.items[0].counterpartImageUrl").value("/api/user-images/" + sellerImageKey));
        mvc.perform(get("/api/chat-rooms/" + roomId).header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.counterpartImageUrl").value("/api/user-images/" + sellerImageKey));

        // 판매자가 보는 목록·상세에는 구매자(상대) 사진만 나온다.
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(seller)))
                .andExpect(jsonPath("$.items[0].counterpartImageUrl").value("/api/user-images/" + buyerImageKey));
        mvc.perform(get("/api/chat-rooms/" + roomId).header("Authorization", bearer(seller)))
                .andExpect(jsonPath("$.counterpartImageUrl").value("/api/user-images/" + buyerImageKey));
    }

    @Test
    void realPaymentFinalizationCreatesOneRoomAndRetryReusesIt() {
        long listing = listing("NORMAL", BUYER);
        jdbc.sql("UPDATE listing SET status='PAYMENT_PENDING' WHERE id=:id").param("id",listing).update();
        var payment = payments.saveAndFlush(Payment.forHuman(
                listing,BUYER,null,90000,2,3000,"SHIPPING",0,"finalize-"+UUID.randomUUID(),null,null));
        Long finalized = finalizer.finalizeSuccess(payment.getId(),"chat-payment-key",java.time.Instant.now());
        assertThat(finalizer.finalizeSuccess(payment.getId(),"chat-payment-key",java.time.Instant.now())).isEqualTo(finalized);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_room WHERE order_id=:id").param("id",finalized)
                .query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT buyer_id FROM chat_room WHERE order_id=:id").param("id",finalized)
                .query(Long.class).single()).isEqualTo(BUYER);
    }

    @Test
    void participantOnlyEvenAdminAndMissingResources() throws Exception {
        mvc.perform(get("/api/chat-rooms/" + roomId)).andExpect(status().isUnauthorized());
        for (String token : List.of(outsider, admin)) {
            mvc.perform(get("/api/chat-rooms/" + roomId).header("Authorization",bearer(token)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ROOM_ACCESS_FORBIDDEN"));
            send(token, "{\"type\":\"TEXT\",\"text\":\"x\"}").andExpect(status().isForbidden());
            mvc.perform(post("/api/chat-rooms/" + roomId + "/read").header("Authorization",bearer(token))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"lastReadMessageId\":1}"))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/chat-rooms/9223372036854775807").header("Authorization",bearer(buyer)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CHAT_ROOM_NOT_FOUND"));
        mvc.perform(post("/api/chat-rooms").header("Authorization",bearer(buyer)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("FEATURE_NOT_FOUND"));
        mvc.perform(delete("/api/chat-rooms/" + roomId + "/messages/1").header("Authorization",bearer(buyer)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("FEATURE_NOT_FOUND"));
    }

    @Test
    void adminReadsOnlyDisputedOrderChatWithoutChangingParticipantMarkers() throws Exception {
        long text = sendText("연석이라고 안내받았습니다");
        mvc.perform(multipart("/api/chat-rooms/" + roomId + "/messages")
                        .file(payload()).file(new MockMultipartFile("images", "seat.png", "image/png", PNG))
                        .header("Authorization", bearer(seller)))
                .andExpect(status().isCreated());
        jdbc.sql("UPDATE `order` SET status='DISPUTED' WHERE id=:id").param("id", orderId).update();
        jdbc.sql("UPDATE chat_room SET buyer_hidden_at=NOW(6), seller_hidden_at=NOW(6) WHERE id=:id")
                .param("id", roomId).update();
        jdbc.sql("""
                INSERT INTO dispute(order_id,reason,description,status,version,created_at,updated_at)
                VALUES (:orderId,'FALSE_ADJACENCY','거래 채팅 확인 필요','OPEN',0,NOW(6),NOW(6))
                """).param("orderId", orderId).update();
        long disputeId = jdbc.sql("SELECT id FROM dispute WHERE order_id=:orderId")
                .param("orderId", orderId).query(Long.class).single();
        Long buyerRead = jdbc.sql("SELECT buyer_last_read_message_id FROM chat_room WHERE id=:id")
                .param("id", roomId).query(Long.class).optional().orElse(null);
        Long sellerRead = jdbc.sql("SELECT seller_last_read_message_id FROM chat_room WHERE id=:id")
                .param("id", roomId).query(Long.class).optional().orElse(null);

        mvc.perform(get("/api/admin/disputes/" + disputeId + "/chat")
                        .param("limit", "1").header("Authorization", bearer(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roomId").value(roomId))
                .andExpect(jsonPath("$.items[0].senderRole").value("SELLER"))
                .andExpect(jsonPath("$.items[0].images[0].imageUrl").exists())
                .andExpect(jsonPath("$.hasNext").value(true));

        assertThat(jdbc.sql("SELECT buyer_last_read_message_id FROM chat_room WHERE id=:id")
                .param("id", roomId).query(Long.class).optional().orElse(null)).isEqualTo(buyerRead);
        assertThat(jdbc.sql("SELECT seller_last_read_message_id FROM chat_room WHERE id=:id")
                .param("id", roomId).query(Long.class).optional().orElse(null)).isEqualTo(sellerRead);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM admin_dispute_chat_audit WHERE dispute_id=:id")
                .param("id", disputeId).query(Long.class).single()).isEqualTo(1);

        mvc.perform(get("/api/admin/disputes/" + disputeId + "/chat")
                        .header("Authorization", bearer(buyer)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/disputes/999999/chat").header("Authorization", bearer(admin)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("DISPUTE_CHAT_NOT_FOUND"));

        long imageId = jdbc.sql("SELECT id FROM chat_message_image ORDER BY id DESC LIMIT 1")
                .query(Long.class).single();
        mvc.perform(get("/api/admin/disputes/" + disputeId + "/chat-images/" + imageId)
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isOk()).andExpect(content().bytes(PNG));
        mvc.perform(get("/api/admin/disputes/999999/chat-images/" + imageId)
                        .header("Authorization", bearer(admin)))
                .andExpect(status().isNotFound());
        assertThat(text).isPositive();
    }

    @Test
    void hideRemovesRoomOnlyFromRequesterListAndOnlyWhenOrderIsClosed() throws Exception {
        long message = sendText("거래 끝나고 남은 대화");
        // 진행 중(PAID)에는 감출 수 없다 — 주소·PIN 전달이 이 방으로 온다.
        // 목록의 canHide가 그 판정을 그대로 실어 보내므로 프론트가 409를 맞기 전에 알 수 있다.
        mvc.perform(delete("/api/chat-rooms/" + roomId).header("Authorization", bearer(buyer)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ORDER_IN_PROGRESS"));
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.items[0].roomId").value(roomId))
                .andExpect(jsonPath("$.items[0].canHide").value(false));
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(seller)))
                .andExpect(jsonPath("$.items[0].canHide").value(false));

        jdbc.sql("UPDATE `order` SET status='CONFIRMED' WHERE id=:id").param("id", orderId).update();
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.items[0].canHide").value(true));
        mvc.perform(delete("/api/chat-rooms/" + roomId).header("Authorization", bearer(buyer)))
                .andExpect(status().isNoContent());

        // 구매자 목록에서만 사라지고, 판매자 목록과 메시지 원본은 그대로다.
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/chat-rooms").param("hidden", "true").header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.items[0].roomId").value(roomId));
        mvc.perform(get("/api/chat-rooms").param("role", "BUYER").header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(seller)))
                .andExpect(jsonPath("$.items[0].roomId").value(roomId))
                .andExpect(jsonPath("$.items[0].canHide").value(true));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_message WHERE room_id=:id").param("id", roomId)
                .query(Long.class).single()).isEqualTo(1);

        // 주문 상세로 직접 들어오면 대화는 그대로 보인다.
        mvc.perform(get("/api/chat-rooms/" + roomId).header("Authorization", bearer(buyer)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/chat-rooms/" + roomId + "/messages").header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.items[0].messageId").value(message));

        // 재전송해도 결과가 같고 숨긴 시각이 밀리지 않는다.
        java.sql.Timestamp hiddenAt = jdbc.sql("SELECT buyer_hidden_at FROM chat_room WHERE id=:id").param("id", roomId)
                .query(java.sql.Timestamp.class).single();
        mvc.perform(delete("/api/chat-rooms/" + roomId).header("Authorization", bearer(buyer)))
                .andExpect(status().isNoContent());
        assertThat(jdbc.sql("SELECT buyer_hidden_at FROM chat_room WHERE id=:id").param("id", roomId)
                .query(java.sql.Timestamp.class).single()).isEqualTo(hiddenAt);

        // 상대의 새 메시지는 다시 확인해야 하므로 양쪽 목록에 방을 되살린다.
        mvc.perform(post("/api/chat-rooms/" + roomId + "/messages").header("Authorization", bearer(seller))
                .contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"TEXT\",\"text\":\"나중에\"}"))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.items[0].roomId").value(roomId));

        // 사용자가 숨김 목록에서 직접 복원할 수도 있다.
        mvc.perform(delete("/api/chat-rooms/" + roomId).header("Authorization", bearer(buyer)))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/chat-rooms/" + roomId + "/restore").header("Authorization", bearer(buyer)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/chat-rooms").header("Authorization", bearer(buyer)))
                .andExpect(jsonPath("$.items[0].roomId").value(roomId));

        // 참여자만 감출 수 있다.
        for (String token : List.of(outsider, admin)) {
            mvc.perform(delete("/api/chat-rooms/" + roomId).header("Authorization", bearer(token)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ROOM_ACCESS_FORBIDDEN"));
            mvc.perform(post("/api/chat-rooms/" + roomId + "/restore").header("Authorization", bearer(token)))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ROOM_ACCESS_FORBIDDEN"));
        }
        mvc.perform(delete("/api/chat-rooms/9223372036854775807").header("Authorization", bearer(buyer)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CHAT_ROOM_NOT_FOUND"));
    }

    @Test
    void sendsUnreadReadMonotonicAndRecoveryPagination() throws Exception {
        long first = sendText("첫째");
        long second = sendText("둘째");
        long third = sendText("셋째");
        mvc.perform(get("/api/chat-rooms/" + roomId).header("Authorization",bearer(seller)))
                .andExpect(jsonPath("$.unreadCount").value(3)).andExpect(jsonPath("$.myLastReadMessageId").isEmpty());
        mvc.perform(get("/api/chat-rooms").header("Authorization",bearer(seller)))
                .andExpect(jsonPath("$.items[0].unreadCount").value(3));
        mvc.perform(get("/api/chat-rooms/" + roomId).header("Authorization",bearer(buyer)))
                .andExpect(jsonPath("$.unreadCount").value(0));
        read(seller, second).andExpect(jsonPath("$.unreadCount").value(1));
        read(seller, first).andExpect(jsonPath("$.lastReadMessageId").value(second));
        var page = json.readTree(mvc.perform(get("/api/chat-rooms/" + roomId + "/messages")
                .param("limit","1").header("Authorization",bearer(seller))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].messageId").value(third)).andReturn().getResponse().getContentAsString());
        mvc.perform(get("/api/chat-rooms/" + roomId + "/messages").param("limit","1")
                .param("cursor",page.get("nextCursor").asText()).header("Authorization",bearer(seller)))
                .andExpect(jsonPath("$.items[0].messageId").value(second));
        page = json.readTree(mvc.perform(get("/api/chat-rooms/" + roomId + "/messages").param("limit","1")
                .param("afterMessageId",Long.toString(first)).header("Authorization",bearer(seller)))
                .andExpect(jsonPath("$.items[0].messageId").value(second))
                .andReturn().getResponse().getContentAsString());
        mvc.perform(get("/api/chat-rooms/" + roomId + "/messages").param("limit","1")
                .param("afterMessageId",Long.toString(first)).param("cursor",page.get("nextCursor").asText())
                .header("Authorization",bearer(seller))).andExpect(jsonPath("$.items[0].messageId").value(third))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/chat-rooms/" + roomId + "/messages").param("cursor",page.get("nextCursor").asText())
                .header("Authorization",bearer(seller))).andExpect(status().isBadRequest());
        read(seller, Long.MAX_VALUE).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("MESSAGE_NOT_IN_ROOM"));
    }

    @Test
    void roomCursorStableTiesAndScoped() throws Exception {
        long otherListing = listing("NORMAL", BUYER);
        long otherOrder = order(otherListing);
        long otherRoom = tx().execute(status -> opening.openForOrder(otherOrder, otherListing, BUYER));
        jdbc.sql("UPDATE chat_room SET created_at='2026-09-03 00:00:00.000000'").update();
        JsonNode first = json.readTree(mvc.perform(get("/api/chat-rooms").param("limit","1")
                .header("Authorization",bearer(buyer))).andExpect(jsonPath("$.items[0].roomId").value(otherRoom))
                .andReturn().getResponse().getContentAsString());
        String cursor = first.get("nextCursor").asText();
        mvc.perform(get("/api/chat-rooms").param("limit","1").param("cursor",cursor)
                .header("Authorization",bearer(buyer))).andExpect(jsonPath("$.items[0].roomId").value(roomId))
                .andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get("/api/chat-rooms").param("cursor",cursor).param("role","BUYER")
                .header("Authorization",bearer(buyer))).andExpect(status().isBadRequest());
        sendText("최근");
        mvc.perform(get("/api/chat-rooms").header("Authorization",bearer(buyer)))
                .andExpect(jsonPath("$.items[0].roomId").value(roomId));
    }

    /** OFFER-CHAT-011: 산 방과 판 방이 한 목록에 최신순으로 섞이고, 숨김과 커서도 두 쪽에 똑같이 걸린다. */
    @Test
    void roomsBoughtAndSoldShareOneOrderedList() throws Exception {
        long soldFirst = roomSoldByBuyer();
        long soldSecond = roomSoldByBuyer();
        // 시각이 모두 같으면 방 번호 역순이다. 산 방(roomId)이 판 방들보다 먼저 만들어졌다.
        jdbc.sql("UPDATE chat_room SET created_at='2026-09-03 00:00:00.000000'").update();
        assertThat(roomIds(buyer, Map.of())).containsExactly(soldSecond, soldFirst, roomId);
        assertThat(roomIds(buyer, Map.of("role", "BUYER"))).containsExactly(roomId);
        assertThat(roomIds(buyer, Map.of("role", "SELLER"))).containsExactly(soldSecond, soldFirst);
        // 상대가 판 방, 상대가 산 방은 각자의 목록에만 있다.
        assertThat(roomIds(seller, Map.of())).containsExactly(roomId);
        assertThat(roomIds(outsider, Map.of())).containsExactly(soldSecond, soldFirst);

        // 한 건씩 넘겨도 두 쪽을 오가며 빠지거나 겹치지 않는다.
        jdbc.sql("UPDATE chat_room SET created_at='2026-09-04 00:00:00.000000' WHERE id=:id").param("id", soldFirst).update();
        jdbc.sql("UPDATE chat_room SET created_at='2026-09-05 00:00:00.000000' WHERE id=:id").param("id", roomId).update();
        List<Long> walked = new ArrayList<>();
        String cursor = null;
        do {
            var request = get("/api/chat-rooms").param("limit", "1").header("Authorization", bearer(buyer));
            if (cursor != null) { request.param("cursor", cursor); }
            JsonNode page = json.readTree(mvc.perform(request).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            page.get("items").forEach(item -> walked.add(item.get("roomId").asLong()));
            cursor = page.get("hasNext").asBoolean() ? page.get("nextCursor").asText() : null;
        } while (cursor != null && walked.size() < 10);
        assertThat(walked).containsExactly(roomId, soldFirst, soldSecond);

        // 숨김은 내 쪽 표시만 본다. 상대가 숨긴 방은 내 목록에 그대로 있다.
        jdbc.sql("UPDATE chat_room SET seller_hidden_at=NOW(6) WHERE id IN (:a,:b)")
                .param("a", soldFirst).param("b", roomId).update();
        assertThat(roomIds(buyer, Map.of())).containsExactly(roomId, soldSecond);
        assertThat(roomIds(buyer, Map.of("hidden", "true"))).containsExactly(soldFirst);
        assertThat(roomIds(seller, Map.of("hidden", "true"))).containsExactly(roomId);
    }

    /** 구매자가 판매자로 나선 방. 산 사람은 outsider다. */
    private long roomSoldByBuyer() {
        long listing = listing("NORMAL", OUTSIDER);
        jdbc.sql("UPDATE listing SET seller_id=:seller WHERE id=:id").param("seller", BUYER).param("id", listing).update();
        var payment = payments.saveAndFlush(Payment.forHuman(listing,OUTSIDER,null,90000,2,3000,"SHIPPING",0,"chat-"+UUID.randomUUID(),null,null));
        long order = orders.saveAndFlush(Order.paid(payment.getId(),listing,OUTSIDER,null,90000,2,3000,183000,"SHIPPING")).getId();
        return tx().execute(status -> opening.openForOrder(order, listing, OUTSIDER));
    }

    private List<Long> roomIds(String token, Map<String, String> params) throws Exception {
        var request = get("/api/chat-rooms").header("Authorization", bearer(token));
        params.forEach(request::param);
        List<Long> ids = new ArrayList<>();
        json.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .get("items").forEach(item -> ids.add(item.get("roomId").asLong()));
        return ids;
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"type\":\"VOICE\"}", "{\"type\":\"TEXT\",\"text\":\"  \"}",
            "{\"type\":\"TEXT\"}"})
    void invalidValuesAre422(String payload) throws Exception { send(buyer,payload).andExpect(status().isUnprocessableEntity()); }

    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"TEXT\",\"text\":\"x\",\"replyTo\":1}",
            "{\"type\":\"IMAGE\"}", "{\"type\":\"TEXT\",\"text\":123}", "[]"})
    void malformedSchemasAre400(String payload) throws Exception { send(buyer,payload).andExpect(status().isBadRequest()); }

    @Test
    void textAndQueryBoundaries() throws Exception {
        send(buyer,json.writeValueAsString(Map.of("type","TEXT","text","가".repeat(2000)))).andExpect(status().isCreated());
        send(buyer,json.writeValueAsString(Map.of("type","TEXT","text","가".repeat(2001)))).andExpect(status().isUnprocessableEntity());
        for (String limit : List.of("0","101","-1","abc")) {
            mvc.perform(get("/api/chat-rooms").param("limit",limit).header("Authorization",bearer(buyer)))
                    .andExpect(status().isUnprocessableEntity());
        }
        mvc.perform(get("/api/chat-rooms").param("cursor","bad").header("Authorization",bearer(buyer))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/chat-rooms").param("typo","x").header("Authorization",bearer(buyer))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/chat-rooms/" + roomId + "/messages").param("afterMessageId","x")
                .header("Authorization",bearer(buyer))).andExpect(status().isUnprocessableEntity());
    }

    @Test
    void imageBytesAreSniffedStoredPrivatelyAndListed() throws Exception {
        var result = mvc.perform(multipart("/api/chat-rooms/" + roomId + "/messages")
                .file(payload()).file(new MockMultipartFile("images","wrong.jpg","text/plain",PNG))
                .file(new MockMultipartFile("images","two.png","image/png",PNG))
                .header("Authorization",bearer(buyer))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.images[0].mimeType").value("image/png"))
                .andExpect(jsonPath("$.images[0].filePath").doesNotExist())
                .andExpect(jsonPath("$.text").isEmpty()).andReturn();
        String url = json.readTree(result.getResponse().getContentAsString()).get("images").get(0).get("imageUrl").asText();
        mvc.perform(get(url).header("Authorization",bearer(seller))).andExpect(status().isOk())
                .andExpect(content().bytes(PNG)).andExpect(header().string("Cache-Control","no-store"));
        mvc.perform(get(url).header("Authorization",bearer(admin))).andExpect(status().isForbidden());
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/chat-rooms").header("Authorization",bearer(seller)))
                .andExpect(jsonPath("$.items[0].lastMessage.preview").value("사진 2장"));
        assertThat(fileCount()).isEqualTo(2);
    }

    @Test
    void invalidImageBatchLeavesNoRowsOrFiles() throws Exception {
        var six = multipart("/api/chat-rooms/" + roomId + "/messages").file(payload());
        for (int i=0;i<6;i++) { six.file(new MockMultipartFile("images",i+".png","image/png",PNG)); }
        mvc.perform(six.header("Authorization",bearer(buyer))).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IMAGE_COUNT_EXCEEDED"));
        mvc.perform(multipart("/api/chat-rooms/" + roomId + "/messages").file(payload())
                .file(new MockMultipartFile("images","ok.png","image/png",PNG))
                .file(new MockMultipartFile("images","bad.png","image/png",new byte[]{1,2}))
                .header("Authorization",bearer(buyer))).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IMAGE_TYPE_NOT_ALLOWED"));
        mvc.perform(multipart("/api/chat-rooms/" + roomId + "/messages").file(payload())
                .file(new MockMultipartFile("images","big.png","image/png",new byte[5*1024*1024+1]))
                .header("Authorization",bearer(buyer))).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IMAGE_TOO_LARGE"));
        assertThat(fileCount()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_message").query(Long.class).single()).isZero();
    }

    @Test
    void databaseRollbackRemovesImagesAndReadMarker() throws Exception {
        assertThatThrownBy(() -> tx().executeWithoutResult(status -> {
            service.send(roomId,BUYER,json.readTree("{\"type\":\"IMAGE\"}"),true,
                    List.of(new MockMultipartFile("images","a.png","image/png",PNG)));
            throw new IllegalStateException("rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(fileCount()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_message_image").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_message").query(Long.class).single()).isZero();
        assertThat(service.detail(roomId,BUYER).myLastReadMessageId()).isNull();
    }

    @Test
    void partialStorageFailureRollsBackAlreadyStoredImage() throws Exception {
        org.mockito.Mockito.doAnswer(call -> {
            if ((int) call.getArgument(2) == 2) {
                throw ApiException.of(com.getit.common.error.ErrorCode.INTERNAL_ERROR);
            }
            return call.callRealMethod();
        }).when(storage).store(org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyInt(),org.mockito.ArgumentMatchers.any());
        mvc.perform(multipart("/api/chat-rooms/" + roomId + "/messages").file(payload())
                .file(new MockMultipartFile("images","a.png","image/png",PNG))
                .file(new MockMultipartFile("images","b.png","image/png",PNG))
                .header("Authorization",bearer(buyer))).andExpect(status().isInternalServerError());
        assertThat(fileCount()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_message_image").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_message").query(Long.class).single()).isZero();
        assertThat(service.detail(roomId,BUYER).myLastReadMessageId()).isNull();
    }

    @Test
    void concurrentReadsNeverMoveBackwards() throws Exception {
        long first=sendText("one"), last=sendText("two");
        try (var executor=Executors.newFixedThreadPool(2)) {
            var gate=new CountDownLatch(1);
            var jobs=List.of(first,last).stream().map(id -> executor.submit(() -> {
                gate.await();
                service.read(roomId,SELLER,json.readTree("{\"lastReadMessageId\":"+id+"}"));
                return true;
            })).toList();
            gate.countDown();
            for (var job:jobs) { assertThat(job.get(10,TimeUnit.SECONDS)).isTrue(); }
        }
        assertThat(service.detail(roomId,SELLER).myLastReadMessageId()).isEqualTo(last);
    }

    @Test
    void websocketAuthenticatesAuthorizesAndPublishesOnlyCommittedMessages() throws Exception {
        try (var socket = new RawStompClient(port)) {
            socket.connect(seller);
            socket.await("CONNECTED");
            socket.send("SUBSCRIBE\nid:test\ndestination:/sub/chat-rooms/" + roomId + "\n\n");
            awaitSubscription();
            long sent = sendText("실시간");
            String frame = socket.await("MESSAGE");
            JsonNode event = json.readTree(frame.substring(frame.indexOf("\n\n") + 2));
            assertThat(event.get("eventType").asText()).isEqualTo("MESSAGE_CREATED");
            assertThat(event.get("roomId").asLong()).isEqualTo(roomId);
            assertThat(event.get("message").get("messageId").asLong()).isEqualTo(sent);
            assertThat(event.get("message").has("roomId")).isFalse();
            assertThatThrownBy(() -> tx().executeWithoutResult(status -> {
                service.send(roomId,BUYER,json.readTree("{\"type\":\"TEXT\",\"text\":\"취소\"}"),false,List.of());
                throw new IllegalStateException("rollback");
            })).isInstanceOf(IllegalStateException.class);
            assertThat(socket.frames.poll(300, TimeUnit.MILLISECONDS)).isNull();
            assertThat(service.messages(roomId,SELLER,Long.toString(sent),null,null).items()).isEmpty();
        }
        for (String token : Arrays.asList(null, "invalid", tokens.issueRefreshToken(BUYER,Role.USER))) {
            try (var socket = new RawStompClient(port)) {
                socket.connect(token);
                socket.await("ERROR");
                socket.closed.get(10,TimeUnit.SECONDS);
            }
        }
        for (String destination : List.of("/sub/chat-rooms/" + roomId, "/sub/chat-rooms/*",
                "/sub/chat-rooms/" + roomId + "/extra", "/sub/price-offers/1")) {
            try (var socket = new RawStompClient(port)) {
                socket.connect(outsider);
                socket.await("CONNECTED");
                socket.send("SUBSCRIBE\nid:denied\ndestination:" + destination + "\n\n");
                socket.await("ERROR");
            }
        }
        try (var socket = new RawStompClient(port)) {
            socket.connect(buyer);
            socket.await("CONNECTED");
            socket.send("SEND\ndestination:/sub/chat-rooms/" + roomId + "\n\nforged");
            socket.await("ERROR");
        }
    }

    private void awaitSubscription() throws Exception {
        var headers = org.springframework.messaging.simp.SimpMessageHeaderAccessor.create(
                org.springframework.messaging.simp.SimpMessageType.MESSAGE);
        headers.setDestination("/sub/chat-rooms/" + roomId);
        var message = org.springframework.messaging.support.MessageBuilder.createMessage(new byte[0],headers.getMessageHeaders());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (broker.getSubscriptionRegistry().findSubscriptions(message).isEmpty()) {
            if (System.nanoTime() > deadline) { throw new AssertionError("구독 등록 시간 초과"); }
            Thread.sleep(20);
        }
    }

    @Test
    void realMultipartTransportUsesChatSpecificLimitsIncludingChunkedRequests() throws Exception {
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            byte[] valid = multipartBytes(PNG);
            var response = upload(client,valid,false);
            assertThat(response.statusCode()).isEqualTo(201);
            assertThat(json.readTree(response.body()).get("images").get(0).get("mimeType").asText()).isEqualTo("image/png");
            byte[] oversized = multipartBytes(new byte[26 * 1024 * 1024]);
            for (boolean chunked : List.of(false,true)) {
                var rejected = upload(client,oversized,chunked);
                assertThat(rejected.statusCode()).isEqualTo(413);
                assertThat(json.readTree(rejected.body()).get("code").asText()).isEqualTo("PAYLOAD_TOO_LARGE");
            }
            assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_message").query(Long.class).single()).isEqualTo(1);
        }
    }

    private byte[] multipartBytes(byte[] image) throws Exception {
        var output = new java.io.ByteArrayOutputStream();
        output.write(("--chat-boundary\r\nContent-Disposition: form-data; name=\"payload\"\r\n"
                + "Content-Type: application/json\r\n\r\n{\"type\":\"IMAGE\"}\r\n"
                + "--chat-boundary\r\nContent-Disposition: form-data; name=\"images\"; filename=\"test.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        output.write(image);
        output.write("\r\n--chat-boundary--\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return output.toByteArray();
    }

    private java.net.http.HttpResponse<String> upload(java.net.http.HttpClient client,byte[] bytes,boolean chunked) throws Exception {
        var body = chunked
                ? java.net.http.HttpRequest.BodyPublishers.ofInputStream(() -> new java.io.ByteArrayInputStream(bytes))
                : java.net.http.HttpRequest.BodyPublishers.ofByteArray(bytes);
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(
                "http://localhost:" + port + "/api/chat-rooms/" + roomId + "/messages"))
                .header("Authorization",bearer(buyer)).header("Content-Type","multipart/form-data; boundary=chat-boundary")
                .timeout(java.time.Duration.ofSeconds(20)).POST(body).build();
        return client.send(request,java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    long listing(String type,long buyerId) {
        jdbc.sql("""
                INSERT INTO listing(seller_id,session_id,type,quantity,seat_type,seat_grade,delivery,
                    price,face_value,status,created_at,updated_at)
                VALUES (:seller,5801,:type,2,'RESERVED','VIP','["SHIPPING"]',100000,110000,
                    'SOLD',NOW(6),NOW(6))
                """).param("seller",SELLER).param("type",type).update();
        return jdbc.sql("SELECT MAX(id) FROM listing").query(Long.class).single();
    }
    long order(long listing) {
        var payment=payments.saveAndFlush(Payment.forHuman(listing,BUYER,null,90000,2,3000,"SHIPPING",0,"chat-"+UUID.randomUUID(),null,null));
        return orders.saveAndFlush(Order.paid(payment.getId(),listing,BUYER,null,90000,2,3000,183000,"SHIPPING")).getId();
    }
    TransactionTemplate tx() { return new TransactionTemplate(transactions); }
    ResultActions send(String token,String body) throws Exception {
        return mvc.perform(post("/api/chat-rooms/"+roomId+"/messages").header("Authorization",bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }
    long sendText(String text) throws Exception {
        return json.readTree(send(buyer,json.writeValueAsString(Map.of("type","TEXT","text",text)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("messageId").asLong();
    }
    ResultActions read(String token,long id) throws Exception {
        return mvc.perform(post("/api/chat-rooms/"+roomId+"/read").header("Authorization",bearer(token))
                .contentType(MediaType.APPLICATION_JSON).content("{\"lastReadMessageId\":"+id+"}"));
    }
    static String bearer(String token) { return "Bearer "+token; }
    static MockMultipartFile payload() {
        return new MockMultipartFile("payload","payload.json","application/json","{\"type\":\"IMAGE\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    static Path tempDirectory() {
        try { return Files.createTempDirectory("getit-chat-test-").toAbsolutePath().normalize(); }
        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
    }
    static long fileCount() throws Exception {
        try (var paths=Files.walk(IMAGE_DIR)) { return paths.filter(Files::isRegularFile).count(); }
    }
    static void removeTestFiles() throws Exception {
        try (var paths=Files.walk(IMAGE_DIR)) {
            for (Path path:paths.sorted(Comparator.reverseOrder()).toList()) {
                if (!path.equals(IMAGE_DIR) && path.normalize().startsWith(IMAGE_DIR)) { Files.delete(path); }
            }
        }
    }
    @AfterAll static void cleanup() throws Exception { removeTestFiles(); Files.delete(IMAGE_DIR); }
}
