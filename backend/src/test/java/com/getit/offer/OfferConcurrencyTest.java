package com.getit.offer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.getit.TestcontainersConfiguration;
import com.getit.common.error.ApiException;
import com.getit.contract.PriceOfferService;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * AC-OFFER-RESV-005 — 수락·결제·만료가 같은 매물 행 잠금을 실제 MySQL에서 경합한다.
 * 먼저 잠근 쪽만 진행하고 나머지는 바뀐 상태를 보고 끝나며, 매물 전이는 정확히 한 번이다.
 *
 * <p>테스트 트랜잭션에 묶이면 병렬 경합이 생기지 않으므로 커밋되는 진짜 트랜잭션을 스레드마다 연다.
 */
@SpringBootTest(properties = "getit.scheduling.enabled=false")
@Import(TestcontainersConfiguration.class)
class OfferConcurrencyTest {
    static final long SELLER = 59901, B = 59902, C = 59903;
    static final long LISTING = 59901;

    @Autowired JdbcClient jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired OfferService offers;
    @Autowired OfferExpiryService expiry;
    @Autowired PriceOfferService payable;
    @MockitoBean OfferEventPublisher publisher;

    private TransactionTemplate tx() { return new TransactionTemplate(transactions); }

    @BeforeEach
    void fixtures() {
        tx().executeWithoutResult(status -> {
            for (long id : new long[] {SELLER, B, C}) {
                jdbc.sql("INSERT INTO `user`(id,email,password_hash,nickname,created_at,updated_at) VALUES(:id,:email,'x',:nick,UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))")
                        .param("id", id).param("email", "race" + id + "@example.test").param("nick", "경합" + id).update();
            }
            jdbc.sql("INSERT INTO performance(id,kopis_id,title,venue_name,starts_on,ends_on,created_at,updated_at) VALUES(59901,'RACE59901','공연','공연장','2026-01-01','2099-12-31',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))").update();
            jdbc.sql("INSERT INTO performance_session(id,performance_id,starts_at,created_at) VALUES(59901,59901,'2099-09-20 10:00:00',UTC_TIMESTAMP(6))").update();
            jdbc.sql("""
                    INSERT INTO listing (id,seller_id,session_id,type,quantity,seat_type,seat_grade,floor,zone,row_no,seat_numbers,
                      seller_attested_adjacent,delivery,price,face_value,negotiable,status,version,created_at,updated_at)
                    VALUES (:id,:seller,59901,'NORMAL',1,'RESERVED','VIP',1,'A','12','[8]',FALSE,'["PIN"]',100000,100000,TRUE,
                      'AVAILABLE',0,'2026-09-01 00:00:00','2026-09-01 00:00:00')
                    """).param("id", LISTING).param("seller", SELLER).update();
        });
    }

    private long offer(long buyer, int price) {
        var body = JsonMapper.builder().build().readTree("{\"listingId\":" + LISTING + ",\"offeredPrice\":" + price + "}");
        return tx().execute(status -> offers.create(buyer, body, Instant.now())).priceOfferId();
    }

    private String offerStatus(long id) {
        return jdbc.sql("SELECT status FROM price_offer WHERE id = :id").param("id", id).query(String.class).single();
    }

    private String listingStatus() {
        return jdbc.sql("SELECT status FROM listing WHERE id = :id").param("id", LISTING).query(String.class).single();
    }

    /** 같은 순간 출발하는 작업들. 각자 커밋되는 트랜잭션에서 돌고, 예외는 결과로 돌려준다. */
    private List<Object> race(List<Callable<Object>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch gate = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        for (Callable<Object> task : tasks) {
            futures.add(pool.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                try {
                    return tx().execute(status -> {
                        try {
                            return task.call();
                        } catch (RuntimeException e) {
                            throw e;
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    });
                } catch (RuntimeException e) {
                    return e;
                }
            }));
        }
        gate.countDown();
        List<Object> results = new ArrayList<>();
        for (Future<Object> f : futures) {
            results.add(f.get(30, TimeUnit.SECONDS));
        }
        pool.shutdownNow();
        return results;
    }

    private static long count(List<Object> results, Class<?> type) {
        return results.stream().filter(type::isInstance).count();
    }

    private static long conflicts(List<Object> results, String code) {
        return results.stream().filter(ApiException.class::isInstance).map(ApiException.class::cast)
                .filter(e -> code.equals(e.code())).count();
    }

    /** 두 제안을 동시에 수락하면 하나만 ACCEPTED이고 나머지는 REJECTED 또는 409다. 매물 전이는 1회. */
    @Test
    void concurrentAcceptsReserveTheListingExactlyOnce() throws Exception {
        long b = offer(B, 80000);
        long c = offer(C, 70000);
        var mapper = JsonMapper.builder().build();

        List<Object> results = race(List.of(
                () -> offers.accept(SELLER, b, mapper.readTree("{\"listingVersion\":0}"), Instant.now()),
                () -> offers.accept(SELLER, c, mapper.readTree("{\"listingVersion\":0}"), Instant.now())));

        assertThat(count(results, OfferResponses.Accepted.class)).isEqualTo(1);
        assertThat(conflicts(results, "PRICE_OFFER_NOT_TRANSITIONABLE") + conflicts(results, "LISTING_NOT_AVAILABLE")
                + conflicts(results, "VERSION_CONFLICT")).isEqualTo(1);
        assertThat(listingStatus()).isEqualTo("RESERVED");
        assertThat(jdbc.sql("SELECT version FROM listing WHERE id = :id").param("id", LISTING).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_offer WHERE listing_id = :l AND status = 'ACCEPTED'").param("l", LISTING).query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_offer WHERE listing_id = :l AND status = 'REJECTED'").param("l", LISTING).query(Integer.class).single()).isEqualTo(1);
    }

    /**
     * 수락이 매물 잠금을 기다리는 동안 들어온 제안도 함께 거절된다(OFFER-OFFER-009). 잠금 전에 스냅숏이 고정되면 그 제안을
     * 보지 못해, 팔린 매물에 PENDING이 남고 구매자는 거절 알림을 받지 못한다.
     */
    @Test
    void acceptRejectsAnOfferCommittedWhileItWaitedForTheListing() throws Exception {
        long b = offer(B, 80000);
        var mapper = JsonMapper.builder().build();
        var late = mapper.readTree("{\"listingId\":" + LISTING + ",\"offeredPrice\":70000}");

        long c;
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            List<Future<OfferResponses.Accepted>> accepted = new ArrayList<>();
            c = tx().execute(status -> {
                long id = offers.create(C, late, Instant.now()).priceOfferId();
                accepted.add(pool.submit(() ->
                        offers.accept(SELLER, b, mapper.readTree("{\"listingVersion\":0}"), Instant.now())));
                await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnListing() == 1);
                return id;
            });
            assertThat(accepted.getFirst().get(20, TimeUnit.SECONDS).status()).isEqualTo(OfferStatus.ACCEPTED);
        }

        assertThat(offerStatus(b)).isEqualTo("ACCEPTED");
        assertThat(offerStatus(c)).isEqualTo("REJECTED");
    }

    /** 같은 구매자가 제안을 두 번 눌러도 대기 중인 제안은 하나다(OFFER-OFFER-007). 매물 행을 쥐고 둘 다 기다리게 한 뒤 놓는다. */
    @Test
    void concurrentCreatesLeaveOnePendingOffer() throws Exception {
        var body = JsonMapper.builder().build().readTree("{\"listingId\":" + LISTING + ",\"offeredPrice\":70000}");
        List<Object> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<Object>> started = tx().execute(status -> {
                jdbc.sql("SELECT id FROM listing WHERE id = :id FOR UPDATE").param("id", LISTING).query(Long.class).single();
                Callable<Object> create = () -> {
                    try {
                        return offers.create(B, body, Instant.now());
                    } catch (ApiException e) {
                        return e;
                    }
                };
                List<Future<Object>> both = List.of(pool.submit(create), pool.submit(create));
                await().atMost(Duration.ofSeconds(10)).until(() -> waitingOnListing() == 2);
                return both;
            });
            for (Future<Object> future : started) {
                results.add(future.get(20, TimeUnit.SECONDS));
            }
        }

        assertThat(count(results, OfferResponses.Offer.class)).isEqualTo(1);
        assertThat(conflicts(results, "OFFER_ALREADY_PENDING")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_offer").query(Integer.class).single()).isEqualTo(1);
    }

    /**
     * 제안가 결제가 거절돼 매물이 풀리면 그 제안은 끝난 것이다(OFFER-RESV-007). 살아 있으면 같은 구매자가 더 비싼 제안을
     * 새로 수락받은 뒤 옛 제안가로 결제할 수 있다.
     */
    @Test
    void acceptingANewOfferEndsTheOneWhosePaymentFailed() {
        var mapper = JsonMapper.builder().build();
        long cheap = offer(B, 50000);
        offers.accept(SELLER, cheap, mapper.readTree("{\"listingVersion\":0}"), Instant.now());
        jdbc.sql("UPDATE listing SET status = 'AVAILABLE', reserved_buyer_id = NULL, reserved_until = NULL WHERE id = :id")
                .param("id", LISTING).update();

        long higher = offer(B, 80000);
        offers.accept(SELLER, higher, mapper.readTree("{\"listingVersion\":1}"), Instant.now());

        assertThat(offerStatus(cheap)).isEqualTo("EXPIRED");
        assertThat(offerStatus(higher)).isEqualTo("ACCEPTED");
        assertThatThrownBy(() -> tx().execute(status -> payable.requirePayable(cheap, B)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("PRICE_OFFER_NOT_PAYABLE"));
    }

    private int waitingOnListing() {
        return jdbc.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE() AND l.OBJECT_NAME = 'listing'
                        """).query(Integer.class).single();
    }

    /** 만료 시각이 지난 예약에서 결제 선점과 만료 처리가 동시에 들어오면 한쪽만 성립한다. 어느 쪽이든 상태는 정합이다. */
    @Test
    void paymentClaimAndExpiryContendOnTheListingLockAndExactlyOneWins() throws Exception {
        var mapper = JsonMapper.builder().build();
        long b = offer(B, 80000);
        tx().executeWithoutResult(s -> offers.accept(SELLER, b, mapper.readTree("{\"listingVersion\":0}"), Instant.now()));
        Instant expired = Instant.now().minus(Duration.ofSeconds(1));
        // 예약 창을 이미 지난 상태로 되돌린다. 결제는 창 안이라고 믿고(요청 시각 기준) 들어온다.
        tx().executeWithoutResult(s -> {
            jdbc.sql("UPDATE listing SET reserved_until = :t WHERE id = :id").param("t", LocalDateTime.ofInstant(expired, ZoneOffset.UTC)).param("id", LISTING).update();
            jdbc.sql("UPDATE price_offer SET expires_at = :t WHERE id = :id").param("t", LocalDateTime.ofInstant(Instant.now().plusSeconds(30), ZoneOffset.UTC)).param("id", b).update();
        });

        int paymentWins = 0;
        int expiryWins = 0;
        for (int round = 0; round < 5; round++) {
            List<Object> results = race(List.of(
                    // 제안가 결제 선점의 앞부분: 매물 잠금 → 제안 검증 → RESERVED → PAYMENT_PENDING 조건부 전이.
                    () -> {
                        PriceOfferService.PayableOffer payableOffer = payable.requirePayable(b, B);
                        int moved = jdbc.sql("UPDATE listing SET status = 'PAYMENT_PENDING' WHERE id = :id AND status = 'RESERVED'")
                                .param("id", payableOffer.listingId()).update();
                        if (moved == 0) {
                            throw new IllegalStateException("잠금 뒤에 RESERVED가 아니었다");
                        }
                        return "PAID_CLAIM";
                    },
                    () -> expiry.expire(LISTING, Instant.now())));

            String listing = listingStatus();
            String offer = offerStatus(b);
            if (results.contains("PAID_CLAIM")) {
                paymentWins++;
                assertThat(listing).isEqualTo("PAYMENT_PENDING");
                assertThat(offer).isEqualTo("ACCEPTED");
                assertThat(results).contains(Boolean.FALSE); // 만료는 RESERVED가 아니라 물러났다
                break;
            }
            expiryWins++;
            assertThat(listing).isEqualTo("AVAILABLE");
            assertThat(offer).isEqualTo("EXPIRED");
            assertThat(results).contains(Boolean.TRUE);
            // 만료가 이기면 결제는 잠금 읽기로 EXPIRED를 확인하고 항상 같은 409로 물러난다.
            assertThat(conflicts(results, "PRICE_OFFER_NOT_PAYABLE")).isEqualTo(1);
            // 다음 라운드를 위해 예약을 되살린다.
            tx().executeWithoutResult(s -> {
                jdbc.sql("UPDATE listing SET status = 'RESERVED', reserved_buyer_id = :b, reserved_until = :t WHERE id = :id")
                        .param("b", B).param("t", LocalDateTime.ofInstant(expired, ZoneOffset.UTC)).param("id", LISTING).update();
                jdbc.sql("UPDATE price_offer SET status = 'ACCEPTED', expires_at = :t WHERE id = :id")
                        .param("t", LocalDateTime.ofInstant(Instant.now().plusSeconds(30), ZoneOffset.UTC)).param("id", b).update();
            });
        }
        assertThat(paymentWins + expiryWins).isPositive();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM price_offer WHERE listing_id = :l").param("l", LISTING).query(Integer.class).single()).isEqualTo(1);
    }
}
