package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.rabbitmq.client.Channel;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.List;
import org.hibernate.exception.JDBCConnectionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.CannotCreateTransactionException;

/** 소비자 실패의 갈래(설계 §6.2·§6.3). 기반 장애는 nack, 독 메시지는 reject. */
class ConsumerBackoffTest {

    @Test
    @DisplayName("DB 연결·트랜잭션 시작·잠금 충돌은 기반 장애로 본다")
    void classifiesInfrastructureFailuresAsTransient() {
        assertThat(ConsumerBackoff.isTransient(new CannotGetJdbcConnectionException("down"))).isTrue();
        assertThat(ConsumerBackoff.isTransient(new CannotCreateTransactionException("down",
                new JDBCConnectionException("down", new SQLTransientConnectionException("timeout"))))).isTrue();
        assertThat(ConsumerBackoff.isTransient(new IllegalStateException("wrapped",
                new SQLTransientConnectionException("hikari timeout")))).isTrue();
        // 되돌리는 사이 릴레이가 줄을 지웠을 때(DeliveryRescheduler 주석). 다시 하면 새 줄을 만든다.
        assertThat(ConsumerBackoff.isTransient(
                new ObjectOptimisticLockingFailureException(NotificationDelivery.class, 1L))).isTrue();
    }

    @Test
    @DisplayName("메시지 변환 실패·코드 오류·제약 위반은 기반 장애가 아니다")
    void classifiesPoisonAsNonTransient() {
        assertThat(ConsumerBackoff.isTransient(new IllegalArgumentException("필수 헤더가 없다"))).isFalse();
        assertThat(ConsumerBackoff.isTransient(new IllegalStateException("bug"))).isFalse();
        assertThat(ConsumerBackoff.isTransient(new DataIntegrityViolationException("dup"))).isFalse();
    }

    @Test
    @DisplayName("기반 장애는 기다린 뒤 nack(배달 횟수를 올리지 않는다), 독 메시지는 reject")
    void nacksTransientAndRejectsPoison() throws Exception {
        ConsumerBackoff backoff = new ConsumerBackoff(List.of(Duration.ofMillis(1)));
        Channel channel = mock(Channel.class);
        var log = LoggerFactory.getLogger(ConsumerBackoffTest.class);

        backoff.requeue(channel, 7L, new CannotGetJdbcConnectionException("down"), log, "q");
        backoff.requeue(channel, 8L, new IllegalArgumentException("bad"), log, "q");

        InOrder order = inOrder(channel);
        order.verify(channel).basicNack(7L, false, true);
        order.verify(channel).basicReject(8L, true);
        verify(channel, never()).basicReject(7L, true);
        verify(channel, never()).basicNack(8L, false, true);
    }

    @Test
    @DisplayName("연속 장애마다 대기가 늘고 마지막 값에서 멈추며, 성공하면 처음부터 센다")
    void backoffGrowsCapsAndResets() throws Exception {
        ConsumerBackoff backoff = new ConsumerBackoff(
                List.of(Duration.ofMillis(5), Duration.ofMillis(100), Duration.ofMillis(200)));
        Channel channel = mock(Channel.class);
        var log = LoggerFactory.getLogger(ConsumerBackoffTest.class);
        RuntimeException down = new CannotGetJdbcConnectionException("down");

        long[] waited = new long[5];
        for (int i = 0; i < 4; i++) {
            long start = System.nanoTime();
            backoff.requeue(channel, i, down, log, "q");
            waited[i] = Duration.ofNanos(System.nanoTime() - start).toMillis();
        }
        backoff.succeeded();
        long start = System.nanoTime();
        backoff.requeue(channel, 9, down, log, "q");
        waited[4] = Duration.ofNanos(System.nanoTime() - start).toMillis();

        assertThat(waited[0]).isLessThan(100L);
        assertThat(waited[1]).isBetween(100L, 199L);
        assertThat(waited[2]).isGreaterThanOrEqualTo(200L);
        assertThat(waited[3]).isGreaterThanOrEqualTo(200L);
        assertThat(waited[4]).isLessThan(100L);
    }

    @Test
    @DisplayName("연속 장애는 소비자(스레드)마다 따로 센다 — 여럿이 한꺼번에 실패해도 첫 대기부터 시작한다")
    void countsConsecutiveFailuresPerConsumerThread() throws Exception {
        ConsumerBackoff backoff = new ConsumerBackoff(List.of(Duration.ofMillis(5), Duration.ofMillis(400)));
        Channel channel = mock(Channel.class);
        var log = LoggerFactory.getLogger(ConsumerBackoffTest.class);
        RuntimeException down = new CannotGetJdbcConnectionException("down");
        backoff.requeue(channel, 1, down, log, "q"); // 이 스레드의 다음 대기는 400ms다

        long[] other = new long[1];
        Thread second = new Thread(() -> {
            long start = System.nanoTime();
            try {
                backoff.requeue(channel, 2, down, log, "q");
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            other[0] = Duration.ofNanos(System.nanoTime() - start).toMillis();
            backoff.succeeded(); // 다른 소비자의 성공이 이 스레드의 횟수를 지우지 않는다
        });
        second.start();
        second.join();
        long start = System.nanoTime();
        backoff.requeue(channel, 3, down, log, "q");
        long mine = Duration.ofNanos(System.nanoTime() - start).toMillis();

        assertThat(other[0]).isLessThan(400L);
        assertThat(mine).isGreaterThanOrEqualTo(400L);
    }
}
