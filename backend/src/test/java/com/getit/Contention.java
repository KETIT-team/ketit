package com.getit;

import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 두 일을 정말로 같은 순간에 부딪히게 한다.
 *
 * <p>다툴 행을 먼저 쥐고, 둘이 모두 잠금 앞에서 기다리는 것을 DB에서 확인한 뒤 놓는다. 뒤에 온 쪽은 그 행이 아니라
 * 앞에 온 쪽이 쥔 다른 잠금(유니크 키 등)에서 기다릴 수 있어, 어느 표인지는 가리지 않는다. 스레드를 함께 출발시키기만 하면
 * 대개 하나가 끝난 뒤 다른 하나가 시작해, 잠금이 없어도 테스트가 통과한다.
 */
public final class Contention {

    private Contention() {
    }

    /** @return 두 일의 결과. 넣은 순서다 */
    public static <T> List<T> collide(JdbcClient jdbc, PlatformTransactionManager transactionManager,
            String table, long rowId, Callable<T> first, Callable<T> second) throws Exception {

        List<T> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            List<Future<T>> started = new TransactionTemplate(transactionManager).execute(tx -> {
                jdbc.sql("SELECT id FROM `" + table + "` WHERE id = :id FOR UPDATE")
                        .param("id", rowId).query(Long.class).single();
                Future<T> one = pool.submit(first);
                await().atMost(Duration.ofSeconds(10)).until(() -> waiting(jdbc) == 1);
                Future<T> two = pool.submit(second);
                await().atMost(Duration.ofSeconds(10)).until(() -> waiting(jdbc) == 2);
                return List.of(one, two);
            });
            for (Future<T> future : started) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
        }
        return results;
    }

    /** 이 데이터베이스에서 잠금을 기다리는 트랜잭션 수. */
    private static int waiting(JdbcClient jdbc) {
        return jdbc.sql("""
                        SELECT COUNT(DISTINCT w.REQUESTING_ENGINE_TRANSACTION_ID)
                        FROM performance_schema.data_lock_waits w
                        JOIN performance_schema.data_locks l
                          ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID
                        WHERE l.OBJECT_SCHEMA = DATABASE()
                        """).query(Integer.class).single();
    }
}
