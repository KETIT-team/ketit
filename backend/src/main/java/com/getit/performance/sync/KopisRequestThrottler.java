package com.getit.performance.sync;

import java.time.Duration;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.stereotype.Component;

/** KOPIS의 초당 호출 제한을 넘지 않도록 프로세스 내 호출 간격을 직렬화한다. */
@Component
class KopisRequestThrottler {

    private final long intervalNanos;
    private long nextRequestNanos;

    KopisRequestThrottler(KopisProperties properties) {
        Duration interval = properties.getMinRequestInterval();
        this.intervalNanos = Math.max(0L, interval == null ? 0L : interval.toNanos());
    }

    /** {@code synchronized} 안에서 잠들면 JDK 21 가상 스레드가 캐리어 스레드까지 붙잡는다. */
    private final ReentrantLock lock = new ReentrantLock();

    void awaitPermit() {
        lock.lock();
        try {
            long now = System.nanoTime();
            long waitNanos = nextRequestNanos - now;
            if (waitNanos > 0) {
                LockSupport.parkNanos(waitNanos);
            }
            nextRequestNanos = System.nanoTime() + intervalNanos;
        } finally {
            lock.unlock();
        }
    }
}
