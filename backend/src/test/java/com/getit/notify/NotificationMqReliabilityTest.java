package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.common.time.Utc;
import com.getit.matching.ListingMatchingService;
import com.getit.offer.OfferEventPublisher;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.core.MessageListenerContainer;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 아웃박스 + RabbitMQ 경로의 종단 신뢰성(설계 §8). 릴레이·소비자·브로커가 모두 진짜이고
 * {@link WebPushSender}만 목이다(실제 제공자 호출 없음).
 *
 * <p>단정은 두 가지 수치로 말한다. 유실 0 = 기대한 알림 키가 모두 한 번 이상 발송기에 닿았다.
 * 중복 = 키당 한 번을 넘는 발송 횟수의 합. 발송기 호출을 직접 기록하므로 큐·DB 통계(쿼럼 큐는 늦게 갱신된다)에
 * 기대지 않는다.
 *
 * <p><b>이 클래스의 컨텍스트는 끝나면 닫는다.</b> 같은 브로커의 {@code notify.push}를 소비하는 컨텍스트가 캐시에
 * 남아 있으면 다른 클래스의 메시지를 이쪽 목이 삼킨다(그 반대도 마찬가지).
 *
 * <p>브로커 정지 테스트는 공유 컨테이너를 끈다. 끝나면 항상 {@code start_app}으로 되돌린다.
 */
// 실제 대기로 수십 초를 쓴다. CI는 PR에서 빼고 develop·master push에서만 돌린다(build.gradle의 skipSlow).
@Tag("slow")
@SpringBootTest(properties = {
        "getit.scheduling.enabled=true",
        "getit.notification.transport=rabbit",
        "getit.push.vapid.public-key=BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo",
        "getit.push.vapid.private-key=0_VWi7SefKJPtV9Vl5FzQCGgKL9Gx9u0QBl1F5GUES4",
        "getit.push.vapid.subject=https://j15b105.p.ssafy.io"
})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class NotificationMqReliabilityTest {

    private static final long SELLER = 59301;
    private static final long LISTING = 59301;
    private static final long BUYER_BASE = 593100;
    private static final long CHAT_USER = 593001;
    private static final long WAIT_SECONDS = 60;
    /** application.yml의 {@code getit.notification.push-concurrency} 기본값. */
    private static final int PUSH_CONCURRENCY = 5;

    @MockitoBean WebPushSender sender;
    @MockitoBean ListingMatchingService matching;
    @MockitoBean OfferEventPublisher offerEvents;
    @MockitoSpyBean NotificationDeliveryRepository deliveries;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired JwtTokenService tokens;
    @Autowired ObjectMapper mapper;
    @Autowired RabbitTemplate rabbitTemplate;
    @Autowired AmqpAdmin amqpAdmin;
    @Autowired RabbitListenerEndpointRegistry registry;
    @Autowired CachingConnectionFactory connectionFactory;
    @Autowired NotificationPublisher publisher;
    @Autowired PlatformTransactionManager transactions;

    /** 발송기에 닿은 호출 하나. {@code seq}는 전역 도착 순서다. */
    record Sent(long seq, long userId, String title, String body) {
    }

    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private final AtomicLong sequence = new AtomicLong();
    private volatile Runnable afterSend = () -> { };

    @BeforeEach
    void setUp() {
        cleanUp();
        sent.clear();
        sequence.set(0);
        afterSend = () -> { };
        when(sender.send(any(), anyString())).thenAnswer(invocation -> {
            PushSubscription subscription = invocation.getArgument(0);
            JsonNode payload = mapper.readTree((String) invocation.getArgument(1));
            sent.add(new Sent(sequence.getAndIncrement(), subscription.getUserId(),
                    payload.path("title").asString(), payload.path("body").asString()));
            afterSend.run();
            return 201;
        });
    }

    @AfterEach
    void cleanUp() {
        startListeners();
        for (String table : List.of("sms_send_attempt", "notification_delivery", "push_subscription",
                "notification", "notification_channel_setting", "price_offer", "listing",
                "performance_session", "performance", "`user`")) {
            jdbc.sql("DELETE FROM " + table).update();
        }
        purge();
    }

    // ---- 1. 우선순위 ---------------------------------------------------------

    @Test
    @DisplayName("수락 알림은 같이 쏟아진 거절 300건보다 먼저 발송된다")
    void acceptedNotificationBeatsRejections() throws Exception {
        int buyers = 301;
        fixtures(buyers, false);
        List<Long> offerIds = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            offerIds.add(offer(BUYER_BASE + i));
        }
        assertThat(count("notification_delivery")).as("판매자 구독이 없어 제안 도착 줄은 생기지 않는다").isZero();
        sent.clear();

        long acceptedBuyer = BUYER_BASE + 150; // 가운데 구매자. 삽입 순서로는 가장 앞도 가장 뒤도 아니다.
        mvc.perform(post("/api/price-offers/" + offerIds.get(150) + "/accept")
                        .header("Authorization", bearer(SELLER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"listingVersion\":0}"))
                .andExpect(status().isOk());

        assertThat(count("notification_delivery")).isBetween(1L, 301L);
        awaitTrue(Duration.ofSeconds(WAIT_SECONDS), () -> sent.size() >= 301, "301건 발송");

        List<Sent> snapshot = List.copyOf(sent);
        Sent accepted = snapshot.stream().filter(s -> s.userId() == acceptedBuyer).findFirst().orElseThrow();
        long earliestRejected = snapshot.stream().filter(s -> s.userId() != acceptedBuyer)
                .mapToLong(Sent::seq).min().orElseThrow();
        System.out.println("[T9] priority: acceptedSeq=" + accepted.seq() + " earliestRejectedSeq="
                + earliestRejected + " total=" + snapshot.size());
        assertThat(accepted.title()).isEqualTo("가격제안이 수락되었습니다");
        // 소비자가 여럿이라 첫 메시지들은 거의 동시에 발송기에 닿는다. 순서의 보장은 "첫 묶음 안"까지다.
        assertThat(accepted.seq()).isLessThan(PUSH_CONCURRENCY);
        assertThat(snapshot.stream().filter(s -> s.title().equals("가격제안이 수락되었습니다")).count()).isEqualTo(1);
    }

    @Test
    @DisplayName("푸시는 설정한 수만큼 동시에 보내고 문자 소비자는 하나다")
    void pushRunsConcurrentlyAndSmsStaysSingle() {
        insertUser(CHAT_USER);
        subscribe(CHAT_USER);
        AtomicInteger inFlight = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        afterSend = () -> {
            peak.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            pause(Duration.ofMillis(100));
            inFlight.decrementAndGet();
        };
        Set<String> expected = seedOutbox(CHAT_USER, 60, "concurrency");

        awaitAllSeen(expected, Duration.ofSeconds(WAIT_SECONDS));
        settleAfterOutboxEmpty();

        Result result = result(expected);
        System.out.println("[T9] concurrency: peak=" + peak.get() + " loss=" + result.loss()
                + " duplicates=" + result.duplicates());
        assertThat(peak.get()).isEqualTo(PUSH_CONCURRENCY);
        assertThat(result.loss()).isZero();
        assertThat(result.duplicates()).isZero();
        assertThat(activeConsumers(NotificationRabbitConfig.PUSH_QUEUE)).isEqualTo(PUSH_CONCURRENCY);
        assertThat(activeConsumers(NotificationRabbitConfig.SMS_QUEUE)).isEqualTo(1);
    }

    // ---- 2. 채팅 합치기 ------------------------------------------------------

    @Test
    @DisplayName("같은 방 메시지 20통은 푸시 1건으로 합쳐진다")
    void chatBurstCoalescesToOnePush() {
        insertUser(CHAT_USER);
        subscribe(CHAT_USER);
        TransactionTemplate tx = new TransactionTemplate(transactions);
        long start = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            int n = i;
            tx.executeWithoutResult(s -> publisher.notifyChatMessage(CHAT_USER, 777L,
                    "상대님의 새 메시지", "메시지 " + n));
        }
        long burstMillis = (System.nanoTime() - start) / 1_000_000;
        assertThat(burstMillis).as("20통이 합치기 창(3초) 안에 들어와야 한다").isLessThan(3000);
        assertThat(count("notification")).isEqualTo(20);
        assertThat(count("notification_delivery")).as("줄은 방당 한 줄").isEqualTo(1);

        awaitTrue(Duration.ofSeconds(30), () -> !sent.isEmpty(), "푸시 1건 도착");
        // 창이 끝난 뒤 추가로 나가는 것이 없는지 본다(합치기가 깨지면 이 안에 더 닿는다).
        pause(Duration.ofSeconds(4));
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).body()).as("가장 최근 내용으로 갱신된다").isEqualTo("메시지 19");
        System.out.println("[T9] chat: burstMillis=" + burstMillis + " pushes=" + sent.size());
    }

    // ---- 3. 릴레이 장애 --------------------------------------------------------

    @Test
    @DisplayName("릴레이가 컨펌 직후 죽어도 그 배치만 중복되고 유실은 없다")
    void relayCrashAfterConfirmDuplicatesOnlyThatBatch() {
        int total = 100;
        insertUser(CHAT_USER);
        subscribe(CHAT_USER);
        AtomicInteger injected = new AtomicInteger();
        // 스프링 데이터 리포지터리는 인터페이스라 callRealMethod가 안 된다. 한 번 던지고 스텁을 지워
        // 이후 호출은 스파이가 진짜 빈으로 넘기게 한다.
        doAnswer(invocation -> {
            injected.incrementAndGet();
            Mockito.reset(deliveries);
            throw new IllegalStateException("주입한 장애: 컨펌 직후 삭제 전에 릴레이가 죽음");
        }).when(deliveries).deleteIfUnchanged(any(), any(), anyInt(), any(), any(), any());
        Set<String> expected = seedOutbox(CHAT_USER, total, "relay");

        awaitAllSeen(expected, Duration.ofSeconds(WAIT_SECONDS));
        settleAfterOutboxEmpty();

        Result result = result(expected);
        System.out.println("[T9] relayCrash: loss=" + result.loss() + " duplicates=" + result.duplicates()
                + " injected=" + injected.get());
        assertThat(injected.get()).as("장애가 실제로 주입되었다").isGreaterThanOrEqualTo(1);
        assertThat(result.loss()).isZero();
        assertThat(result.duplicates()).isLessThanOrEqualTo(20);
    }

    // ---- 4. 소비자 장애 --------------------------------------------------------

    @Test
    @DisplayName("소비자가 발송 직후 ACK 전에 연결이 끊겨도 중복은 발송 중이던 건까지다")
    void consumerCrashAfterSendDuplicatesOnlyInFlight() {
        int total = 20;
        insertUser(CHAT_USER);
        subscribe(CHAT_USER);
        AtomicBoolean crashed = new AtomicBoolean();
        AtomicInteger crashes = new AtomicInteger();
        afterSend = () -> {
            if (crashed.compareAndSet(false, true)) {
                // 릴레이가 컨펌을 받고 줄을 지운 뒤에 끊는다. 그래야 중복이 소비자 쪽 재배달 하나만 남는다.
                awaitTrue(Duration.ofSeconds(10), () -> count("notification_delivery") == 0, "릴레이 삭제");
                connectionFactory.resetConnection();
                crashes.incrementAndGet();
            }
        };
        Set<String> expected = seedOutbox(CHAT_USER, total, "consumer");

        awaitAllSeen(expected, Duration.ofSeconds(WAIT_SECONDS));
        settleAfterOutboxEmpty();

        Result result = result(expected);
        System.out.println("[T9] consumerCrash: loss=" + result.loss() + " duplicates=" + result.duplicates()
                + " crashes=" + crashes.get());
        assertThat(crashes.get()).as("연결을 실제로 한 번 끊었다").isEqualTo(1);
        assertThat(result.loss()).isZero();
        assertThat(result.duplicates()).isLessThanOrEqualTo(PUSH_CONCURRENCY);
    }

    // ---- 5. 독 메시지 ----------------------------------------------------------

    @Test
    @DisplayName("헤더가 깨진 메시지는 DLQ로 가고 나머지 99건은 발송된다")
    void poisonMessageEndsInDlq() {
        insertUser(CHAT_USER);
        subscribe(CHAT_USER);
        MessageProperties props = new MessageProperties();
        props.setHeader("userId", CHAT_USER); // deliveryKey·channel 없음
        rabbitTemplate.send(NotificationRabbitConfig.PUSH_QUEUE, new Message("{}".getBytes(), props));
        Set<String> expected = seedOutbox(CHAT_USER, 99, "poison");

        awaitAllSeen(expected, Duration.ofSeconds(WAIT_SECONDS));
        Message dead = rabbitTemplate.receive(NotificationRabbitConfig.DLQ, 30_000);

        assertThat(dead).as("독 메시지가 notify.dlq에 도착").isNotNull();
        assertThat(rabbitTemplate.receive(NotificationRabbitConfig.DLQ, 500)).as("DLQ는 1건뿐").isNull();
        settleAfterOutboxEmpty();
        Result result = result(expected);
        System.out.println("[T9] poison: dlq=1 sent=" + sent.size() + " loss=" + result.loss()
                + " duplicates=" + result.duplicates());
        assertThat(sent).hasSize(99);
        assertThat(result.loss()).isZero();
    }

    // ---- 6. 브로커 재시작 ------------------------------------------------------

    @Test
    @DisplayName("큐에 쌓인 메시지는 브로커 재시작 뒤에도 남아 소비자가 시작하면 모두 발송된다")
    void brokerRestartKeepsQueuedMessages() {
        int total = 100;
        insertUser(CHAT_USER);
        subscribe(CHAT_USER);
        stopListeners();
        try {
            Set<String> expected = seedOutbox(CHAT_USER, total, "restart");
            awaitTrue(Duration.ofSeconds(WAIT_SECONDS), () -> count("notification_delivery") == 0,
                    "릴레이가 100건을 큐에 확정");
            assertThat(sent).as("소비자가 멈춰 있어 아직 아무것도 나가지 않았다").isEmpty();

            long stopStart = System.nanoTime();
            TestcontainersConfiguration.rabbitCtl("stop_app");
            TestcontainersConfiguration.rabbitCtl("start_app");
            awaitTrue(Duration.ofSeconds(WAIT_SECONDS), this::brokerQueueReachable, "브로커 복구");
            long restartMillis = (System.nanoTime() - stopStart) / 1_000_000;

            startListeners();
            awaitAllSeen(expected, Duration.ofSeconds(WAIT_SECONDS));
            settleAfterOutboxEmpty();

            Result result = result(expected);
            System.out.println("[T9] brokerRestart: loss=" + result.loss() + " duplicates=" + result.duplicates()
                    + " restartMillis=" + restartMillis);
            assertThat(result.loss()).isZero();
        } finally {
            restoreBroker();
        }
    }

    // ---- 7. 브로커가 꺼진 동안의 거래 ---------------------------------------------

    @Test
    @DisplayName("브로커가 꺼져 있어도 수락 API는 200이고, 복구되면 1분 안에 모두 발송된다")
    void tradeSucceedsWhileBrokerDown() throws Exception {
        int buyers = 3;
        fixtures(buyers, false);
        List<Long> offerIds = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            offerIds.add(offer(BUYER_BASE + i));
        }
        sent.clear();
        try {
            TestcontainersConfiguration.rabbitCtl("stop_app");

            mvc.perform(post("/api/price-offers/" + offerIds.get(0) + "/accept")
                            .header("Authorization", bearer(SELLER))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"listingVersion\":0}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("ACCEPTED"));

            // 수락 1건 + 나머지 거절 2건. 브로커가 없으니 줄이 그대로 쌓여 있다.
            pause(Duration.ofSeconds(2));
            assertThat(count("notification_delivery")).isEqualTo(3);
            assertThat(sent).isEmpty();

            long start = System.nanoTime();
            restoreBroker();
            awaitTrue(Duration.ofSeconds(WAIT_SECONDS), () -> sent.size() >= 3, "복구 뒤 3건 발송");
            long recoveryMillis = (System.nanoTime() - start) / 1_000_000;
            settleAfterOutboxEmpty();

            System.out.println("[T9] tradeWhileBrokerDown: http=200 sent=" + sent.size()
                    + " recoveryMillis=" + recoveryMillis);
            assertThat(recoveryMillis).isLessThan(60_000);
            assertThat(sent.stream().map(Sent::userId).distinct().count()).isEqualTo(3);
            assertThat(count("notification_delivery")).isZero();
        } finally {
            restoreBroker();
        }
    }

    // ---- 도우미: 결과 계산 -------------------------------------------------------

    private record Result(long loss, long duplicates) {
    }

    /** 유실 = 기대 키 중 한 번도 못 본 것의 수, 중복 = 키당 한 번을 넘는 발송의 합. */
    private Result result(Set<String> expected) {
        Set<String> seen = new HashSet<>();
        long duplicates = 0;
        for (Sent s : List.copyOf(sent)) {
            if (!expected.contains(s.body())) {
                continue;
            }
            if (!seen.add(s.body())) {
                duplicates++;
            }
        }
        return new Result(expected.size() - seen.size(), duplicates);
    }

    private void awaitAllSeen(Set<String> expected, Duration timeout) {
        awaitTrue(timeout, () -> {
            Set<String> seen = new HashSet<>();
            for (Sent s : List.copyOf(sent)) {
                seen.add(s.body());
            }
            return seen.containsAll(expected);
        }, expected.size() + "건 모두 발송");
    }

    /** 아웃박스가 비면(릴레이가 다 지움) 마지막 재배달이 닿을 시간을 잠깐 더 준다. */
    private void settleAfterOutboxEmpty() {
        awaitTrue(Duration.ofSeconds(WAIT_SECONDS), () -> count("notification_delivery") == 0, "아웃박스 비움");
        pause(Duration.ofSeconds(3));
    }

    private static void awaitTrue(Duration timeout, BooleanSupplier condition, String what) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            pause(Duration.ofMillis(50));
        }
        assertThat(condition.getAsBoolean()).as("%s (%d초 안에)", what, timeout.toSeconds()).isTrue();
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    // ---- 도우미: 브로커·소비자 -----------------------------------------------------

    private void stopListeners() {
        for (MessageListenerContainer container : registry.getListenerContainers()) {
            container.stop();
        }
        awaitTrue(Duration.ofSeconds(30),
                () -> registry.getListenerContainers().stream().noneMatch(MessageListenerContainer::isRunning),
                "소비자 정지");
    }

    private void startListeners() {
        for (MessageListenerContainer container : registry.getListenerContainers()) {
            if (!container.isRunning()) {
                container.start();
            }
        }
    }

    private int activeConsumers(String queue) {
        return registry.getListenerContainers().stream()
                .map(SimpleMessageListenerContainer.class::cast)
                .filter(c -> List.of(c.getQueueNames()).contains(queue))
                .mapToInt(SimpleMessageListenerContainer::getActiveConsumerCount).sum();
    }

    private boolean brokerQueueReachable() {
        try {
            rabbitTemplate.execute(channel -> channel.queueDeclarePassive(NotificationRabbitConfig.PUSH_QUEUE));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 공유 컨테이너가 꺼진 채로 남지 않게 한다. 이미 떠 있으면 아무 일도 아니다. */
    private void restoreBroker() {
        TestcontainersConfiguration.rabbitCtl("start_app");
        awaitTrue(Duration.ofSeconds(WAIT_SECONDS), this::brokerQueueReachable, "브로커 복구");
    }

    private void purge() {
        for (String queue : List.of(NotificationRabbitConfig.PUSH_QUEUE, NotificationRabbitConfig.SMS_QUEUE,
                NotificationRabbitConfig.DLQ)) {
            amqpAdmin.purgeQueue(queue, true);
        }
    }

    // ---- 도우미: 데이터 -----------------------------------------------------------

    private long count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single();
    }

    private void insertUser(long id) {
        jdbc.sql("""
                INSERT INTO `user`(id,email,password_hash,nickname,review_score,phone_number,
                    phone_verified_at,created_at,updated_at)
                VALUES(:id,:email,'x',:nick,4.20,:phone,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).param("id", id).param("email", "mqrel" + id + "@example.test")
                .param("nick", "사용자" + id).param("phone", "0107" + String.format("%07d", id % 10_000_000)).update();
    }

    private void subscribe(long userId) {
        jdbc.sql("""
                INSERT INTO push_subscription(user_id,endpoint,p256dh,auth,created_at)
                VALUES(:id,:endpoint,'p256dh-value','auth-value',:now)
                """).param("id", userId).param("endpoint", "https://fcm.googleapis.com/fcm/send/" + userId)
                .param("now", Utc.toDb(Instant.now())).update();
    }

    /** 이미 보낼 때가 된 웹 푸시 줄 n개를 아웃박스에 직접 넣는다. 본문이 키다. */
    private Set<String> seedOutbox(long userId, int n, String prefix) {
        Set<String> keys = new HashSet<>();
        Instant due = Instant.now().minusSeconds(5);
        for (int i = 0; i < n; i++) {
            String key = prefix + "-" + i;
            keys.add(key);
            deliveries.save(NotificationDelivery.create(userId, "WEB_PUSH", null, "제목", key, "/p/" + i, null,
                    due, 0, UUID.randomUUID().toString()));
        }
        return keys;
    }

    /** 판매자(구독 없음)·구매자 n명(구독 있음)·가격제안 가능한 매물 하나. */
    private void fixtures(int buyers, boolean sellerSubscribed) {
        insertUser(SELLER);
        if (sellerSubscribed) {
            subscribe(SELLER);
        }
        for (int i = 0; i < buyers; i++) {
            insertUser(BUYER_BASE + i);
            subscribe(BUYER_BASE + i);
        }
        jdbc.sql("""
                INSERT INTO performance(id,kopis_id,title,venue_name,starts_on,ends_on,created_at,updated_at)
                VALUES(59301,'MQRELIABILITY','공연','공연장','2026-01-01','2099-12-31',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance_session(id,performance_id,starts_at,created_at)
                VALUES(59301,59301,'2099-09-20 10:00:00',UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                  seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,
                  created_at,updated_at)
                VALUES (:id,:seller,59301,'NORMAL',1,'RESERVED','VIP',1,'A','12','[8]',FALSE,'["PIN"]',100000,100000,
                  TRUE,'AVAILABLE',0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                """).param("id", LISTING).param("seller", SELLER).update();
    }

    private long offer(long buyer) throws Exception {
        String response = mvc.perform(post("/api/price-offers").header("Authorization", bearer(buyer))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"listingId\":" + LISTING + ",\"offeredPrice\":90000}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(response).get("priceOfferId").asLong();
    }

    private String bearer(long user) {
        return "Bearer " + tokens.issueAccessToken(user, Role.USER);
    }
}
