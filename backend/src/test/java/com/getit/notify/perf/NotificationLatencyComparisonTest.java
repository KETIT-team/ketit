package com.getit.notify.perf;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.getit.TestcontainersConfiguration;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.matching.ListingMatchingService;
import com.getit.notify.PerfPushSenderMock;
import com.getit.notify.PushSubscription;
import com.getit.offer.OfferEventPublisher;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 수락 알림 대기 시간을 전송 방식 {@code db}(옛 일꾼)와 {@code rabbit}(아웃박스 릴레이 + 소비자)에서 같은 코드로
 * 다시 잰다(설계 §8 "전후 재측정"). 장면과 단정은 실험 하네스(AcceptedOrderCompareBase)를 옮겼다.
 *
 * <ul>
 *   <li>control: 거절 대상 없이 수락 1건</li>
 *   <li>same: 같은 매물에서 수락 1건 + 나머지 300명 거절이 동시에 쏟아짐</li>
 *   <li>cross: same 직후 1초 뒤 다른 매물의 수락 1건</li>
 *   <li>mid: cross와 같지만 두 번째 수락을 4초 뒤에 해서 거절 알림을 보내는 도중에 새 수락이 들어오게 함</li>
 * </ul>
 *
 * <p>운영 발송 경로를 그대로 쓰고 외부 푸시 사업자 {@link WebPushSender}만 목이다. 목은 실측 FCM 응답 시간
 * 표본({@code perf/latency-samples-ms.txt})을 고정 시드로 섞어 순환하며 건당 그만큼 잔다.
 * "수락 알림 대기"는 수락 API 응답이 돌아온 때부터 그 구매자의 푸시가 발송기에 닿을 때까지다.
 *
 * <p>단정은 정확성뿐이다. 회원별 정확히 1회 수신, 끝난 뒤 아웃박스 0건. rabbit만 수락 대기 1초 미만을
 * same·cross·mid에서 단정하고 db는 시간을 기록만 한다. 결과는 {@code build/perf/notification-latency-<transport>.csv}.
 *
 * <p>하위 클래스는 컨텍스트를 닫는다. 같은 브로커의 {@code notify.push}를 소비하는 컨텍스트가 캐시에 남으면
 * 다른 클래스의 메시지를 삼킨다.
 */
@Tag("perf")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
abstract class NotificationLatencyComparisonTest implements PerfPushSenderMock {

    private static final long SELLER = 70001;
    private static final long REJECTED_BASE = 71000;
    private static final int REJECTED = 300;
    private static final long ACCEPTED_1 = 72001;
    private static final long ACCEPTED_2 = 72002;
    private static final long LISTING_1 = 70101;
    private static final long LISTING_2 = 70102;
    private static final long SENDS_TIMEOUT_SECONDS = 300;
    private static final long OUTBOX_TIMEOUT_SECONDS = 60;

    @MockitoBean ListingMatchingService matching;
    @MockitoBean OfferEventPublisher offerEvents;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ApplicationContext context;
    @Autowired JwtTokenService tokens;

    /** 전송 방식 이름. 설정 {@code getit.notification.transport}와 같아야 한다. */
    abstract String transport();

    /** 이 방식에서 수락 대기 1초 미만을 단정하는가. */
    abstract boolean assertSubSecond();

    private record Send(long user, long arrivedAt) {
    }

    private final List<Send> sends = new CopyOnWriteArrayList<>();
    private final java.util.concurrent.atomic.AtomicInteger cursor = new java.util.concurrent.atomic.AtomicInteger();
    private final List<String> rows = new ArrayList<>();
    private final List<String[]> table = new ArrayList<>();

    @Test
    void measureAcceptedNotificationLatency() throws Exception {
        long[] delays = loadDelays();
        PerfPushSenderMock.install(context, subscription -> {
            sends.add(new Send(subscription.getUserId(), System.nanoTime()));
            long until = System.nanoTime() + delays[Math.floorMod(cursor.getAndIncrement(), delays.length)];
            while (System.nanoTime() < until) {
                LockSupport.parkNanos(until - System.nanoTime());
            }
        });
        rows.add("scene,transport,accepted_wait_s,accepted2_wait_s,total_notifications,duration_s");
        try {
            for (String scene : List.of("control", "same", "cross", "mid")) {
                measure(scene);
            }
        } finally {
            Path out = Path.of("build/perf/notification-latency-" + transport() + ".csv");
            Files.createDirectories(out.getParent());
            Files.write(out, rows);
            printTable();
        }
    }

    private void measure(String scene) throws Exception {
        reset(scene);
        sends.clear();
        cursor.set(0);

        long[] first = accept(LISTING_1, ACCEPTED_1);
        long[] second = null;
        if (scene.equals("cross") || scene.equals("mid")) {
            long target = first[1] + TimeUnit.SECONDS.toNanos(scene.equals("mid") ? 4 : 1);
            while (System.nanoTime() < target) {
                Thread.sleep(5);
            }
            second = accept(LISTING_2, ACCEPTED_2);
        }
        int expected = switch (scene) {
            case "control" -> 1;
            case "same" -> REJECTED + 1;
            default -> REJECTED + 2;
        };

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SENDS_TIMEOUT_SECONDS);
        while (sends.size() < expected && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        long lastSend = System.nanoTime();
        awaitOutboxEmpty();
        // 끝난 뒤 더 닿는 것이 없는지(중복 발송) 본다. db 일꾼 주기(5초)를 넘겨 기다린다.
        Thread.sleep(transport().equals("db") ? 6_000 : 2_000);
        List<Send> done = List.copyOf(sends);

        Set<Long> expectedUsers = new HashSet<>(List.of(ACCEPTED_1));
        if (second != null) {
            expectedUsers.add(ACCEPTED_2);
        }
        if (!scene.equals("control")) {
            for (int i = 0; i < REJECTED; i++) {
                expectedUsers.add(REJECTED_BASE + i);
            }
        }
        assertThat(done).as(scene + " 발송 수").hasSize(expected);
        assertThat(done.stream().map(Send::user).toList()).as(scene + " 회원별 정확히 1회")
                .containsExactlyInAnyOrderElementsOf(expectedUsers);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_delivery").query(Long.class).single())
                .as(scene + " 아웃박스 잔여").isZero();

        double wait1 = seconds(arrival(done, ACCEPTED_1) - first[1]);
        double wait2 = second == null ? Double.NaN : seconds(arrival(done, ACCEPTED_2) - second[1]);
        double duration = seconds(done.stream().mapToLong(Send::arrivedAt).max().orElse(lastSend) - first[0]);
        String w2 = second == null ? "" : String.format("%.3f", wait2);
        rows.add(String.format("%s,%s,%.3f,%s,%d,%.3f", scene, transport(), wait1, w2, done.size(), duration));
        table.add(new String[] {scene, String.format("%.3f", wait1), second == null ? "-" : w2,
                String.valueOf(done.size()), String.format("%.1f", duration)});

        if (assertSubSecond() && !scene.equals("control")) {
            assertThat(wait1).as(scene + " 수락 알림 대기(초)").isLessThan(1.0);
            if (second != null) {
                assertThat(wait2).as(scene + " 두 번째 수락 알림 대기(초)").isLessThan(1.0);
            }
        }
    }

    private void awaitOutboxEmpty() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(OUTBOX_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (jdbc.sql("SELECT COUNT(*) FROM notification_delivery").query(Long.class).single() == 0) {
                return;
            }
            Thread.sleep(100);
        }
    }

    private void printTable() {
        StringBuilder sb = new StringBuilder("\n[perf] 수락 알림 대기(초) transport=" + transport() + "\n");
        sb.append(String.format("%-8s %12s %12s %8s %10s%n", "scene", "accepted", "accepted2", "total", "duration"));
        for (String[] r : table) {
            sb.append(String.format("%-8s %12s %12s %8s %10s%n", (Object[]) r));
        }
        System.out.println(sb);
    }

    private long[] loadDelays() throws IOException {
        List<Long> values = new ArrayList<>();
        try (InputStream in = getClass().getResourceAsStream("/perf/latency-samples-ms.txt")) {
            assertThat(in).as("실측 표본 파일").isNotNull();
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                if (!line.isBlank()) {
                    values.add(Math.round(Double.parseDouble(line.trim()) * 1_000_000));
                }
            }
        }
        assertThat(values).as("실측 표본").isNotEmpty();
        Collections.shuffle(values, new Random(42));
        return values.stream().mapToLong(Long::longValue).toArray();
    }

    private long[] accept(long listing, long buyer) throws Exception {
        long offerId = jdbc.sql("SELECT id FROM price_offer WHERE listing_id = :l AND buyer_id = :b")
                .param("l", listing).param("b", buyer).query(Long.class).single();
        long before = System.nanoTime();
        mvc.perform(post("/api/price-offers/" + offerId + "/accept")
                        .header("Authorization", "Bearer " + tokens.issueAccessToken(SELLER, Role.USER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"listingVersion\":0}"))
                .andExpect(status().isOk());
        return new long[] {before, System.nanoTime()};
    }

    private void reset(String scene) {
        for (String t : List.of("sms_send_attempt", "notification_delivery", "notification", "push_subscription",
                "notification_channel_setting", "price_offer", "listing", "performance_session",
                "performance", "`user`")) {
            jdbc.sql("DELETE FROM " + t).update();
        }
        List<Long> users = new ArrayList<>(List.of(SELLER, ACCEPTED_1, ACCEPTED_2));
        for (int i = 0; i < REJECTED; i++) {
            users.add(REJECTED_BASE + i);
        }
        for (long id : users) {
            jdbc.sql("""
                    INSERT INTO `user`(id,email,password_hash,nickname,review_score,phone_number,
                        phone_verified_at,created_at,updated_at)
                    VALUES(:id,:email,'x',:nick,4.20,:phone,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                    """).param("id", id).param("email", "perfnotify" + id + "@example.test")
                    .param("nick", "사용자" + id).param("phone", "0107" + id).update();
            if (id != SELLER) {
                jdbc.sql("""
                        INSERT INTO push_subscription(user_id,endpoint,p256dh,auth,created_at)
                        VALUES(:id,:endpoint,'p256dh-value','auth-value',UTC_TIMESTAMP(6))
                        """).param("id", id)
                        // 허용된 푸시 서비스 주소여야 발송기까지 간다. 발송기는 목이라 밖으로 나가지 않는다.
                        .param("endpoint", "https://fcm.googleapis.com/fcm/send/perf-" + id).update();
            }
        }
        jdbc.sql("""
                INSERT INTO performance(id,kopis_id,title,venue_name,starts_on,ends_on,created_at,updated_at)
                VALUES(70101,'PERFNOTIFY','공연','공연장','2026-01-01','2099-12-31',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).update();
        jdbc.sql("""
                INSERT INTO performance_session(id,performance_id,starts_at,created_at)
                VALUES(70101,70101,'2099-09-20 10:00:00',UTC_TIMESTAMP(6))
                """).update();
        for (long listing : List.of(LISTING_1, LISTING_2)) {
            jdbc.sql("""
                    INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,
                      seat_numbers,seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,
                      created_at,updated_at)
                    VALUES (:id,:seller,70101,'NORMAL',1,'RESERVED','VIP',1,'A','12','[8]',FALSE,'["PIN"]',100000,100000,
                      TRUE,'AVAILABLE',0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                    """).param("id", listing).param("seller", SELLER).update();
        }
        offer(LISTING_1, ACCEPTED_1);
        if (!scene.equals("control")) {
            for (int i = 0; i < REJECTED; i++) {
                offer(LISTING_1, REJECTED_BASE + i);
            }
        }
        offer(LISTING_2, ACCEPTED_2);
    }

    private void offer(long listing, long buyer) {
        jdbc.sql("""
                INSERT INTO price_offer(listing_id,buyer_id,offered_price,status,created_at,updated_at)
                VALUES(:l,:b,90000,'PENDING',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))
                """).param("l", listing).param("b", buyer).update();
    }

    private static long arrival(List<Send> done, long user) {
        return done.stream().filter(s -> s.user() == user).mapToLong(Send::arrivedAt).findFirst().orElseThrow();
    }

    private static double seconds(long nanos) {
        return nanos / 1e9;
    }

    private static final String VAPID = "getit.push.vapid.";

    /** 옛 방식: 일꾼이 5초 주기로 알림 대기줄을 읽어 보낸다. */
    @SpringBootTest(properties = {
            "getit.scheduling.enabled=true",
            "getit.notification.transport=db",
            VAPID + "public-key=BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo",
            VAPID + "private-key=0_VWi7SefKJPtV9Vl5FzQCGgKL9Gx9u0QBl1F5GUES4",
            VAPID + "subject=https://j15b105.p.ssafy.io"
    })
    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
    static class DbTransport extends NotificationLatencyComparisonTest {
        @Override String transport() {
            return "db";
        }

        @Override boolean assertSubSecond() {
            return false;
        }
    }

    /** 새 방식: 아웃박스 릴레이가 RabbitMQ로 옮기고 소비자가 보낸다. */
    @SpringBootTest(properties = {
            "getit.scheduling.enabled=true",
            "getit.notification.transport=rabbit",
            VAPID + "public-key=BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo",
            VAPID + "private-key=0_VWi7SefKJPtV9Vl5FzQCGgKL9Gx9u0QBl1F5GUES4",
            VAPID + "subject=https://j15b105.p.ssafy.io"
    })
    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
    static class RabbitTransport extends NotificationLatencyComparisonTest {
        @Override String transport() {
            return "rabbit";
        }

        @Override boolean assertSubSecond() {
            return true;
        }
    }
}
