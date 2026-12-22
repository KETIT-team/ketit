package com.getit.performance;

import com.getit.performance.image.PosterImageService;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 홈 임박 배너가 쓸 포스터를 서버 기동 직후와 주기적으로 미리 변환한다. */
@Component
public class PosterImagePrewarmer {
    private static final int HERO_PERFORMANCE_COUNT = 10;
    private static final int FETCH_SIZE = 32;
    private final LastcallRepository lastcall;
    private final PosterImageService images;
    private final AtomicBoolean running = new AtomicBoolean();

    public PosterImagePrewarmer(LastcallRepository lastcall, PosterImageService images) {
        this.lastcall = lastcall;
        this.images = images;
    }

    @Scheduled(
            initialDelayString = "${getit.poster.prewarm-initial-delay:PT5S}",
            fixedDelayString = "${getit.poster.prewarm-interval:PT6H}")
    public void schedulePrewarm() {
        // 스케줄러 스레드(8개)는 결제 대사·매물 만료와 나눠 쓴다. 14MB 원본 다운로드로 오래 붙잡지
        // 않도록 작업만 가상 스레드에 넘기고 즉시 반환한다.
        if (!running.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
                prewarmHomeHero();
            } finally {
                running.set(false);
            }
        });
    }

    void prewarmHomeHero() {
        LinkedHashSet<String> urls = new LinkedHashSet<>();
        for (LastcallRepository.SessionRow row : lastcall.findSessions(
                Instant.now(), null, null, null, FETCH_SIZE)) {
            if (row.posterUrl() != null && !row.posterUrl().isBlank()) urls.add(row.posterUrl());
            if (urls.size() == HERO_PERFORMANCE_COUNT) break;
        }
        // 홈 배너의 preloadPoster가 요청하는 폭과 같아야 사전 생성분이 쓰인다(posterImageUrl.ts).
        urls.forEach(url -> images.prewarm(url, 320, 480, 640));
    }
}
