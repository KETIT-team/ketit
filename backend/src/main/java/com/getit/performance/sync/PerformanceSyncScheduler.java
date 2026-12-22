package com.getit.performance.sync;

import com.getit.common.time.Kst;
import java.time.LocalDate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "getit.kopis.enabled", havingValue = "true")
public class PerformanceSyncScheduler {

    private final PerformanceSyncService syncService;

    public PerformanceSyncScheduler(PerformanceSyncService syncService) {
        this.syncService = syncService;
    }

    @Scheduled(cron = "${getit.kopis.cron:0 0 4 * * *}", zone = "Asia/Seoul")
    public void synchronizeDaily() {
        syncService.synchronize(LocalDate.now(Kst.ZONE));
    }
}
