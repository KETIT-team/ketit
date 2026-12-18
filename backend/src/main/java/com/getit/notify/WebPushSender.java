package com.getit.notify;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/**
 * 라이브러리 호출을 감싸 <b>HTTP 상태코드만</b> 돌려준다. 채널이 라이브러리 타입을 몰라도 되게
 * 하려는 것이고, 테스트에서 이 한 겹만 가짜로 바꾸면 실제 발송 없이 채널 규칙을 검증할 수 있다.
 *
 * <p><b>라이브러리의 {@code Notification}과 우리 엔터티 {@code Notification}이 이름이 같다.</b>
 * 같은 패키지의 우리 것이 단순 이름 경쟁에서 이기므로 라이브러리 쪽은 반드시 완전한 이름으로 쓴다.
 */
@Component
@ConditionalOnBean(nl.martijndwars.webpush.PushService.class)
class WebPushSender {

    /** 폰이 꺼져 있어도 24시간 안에 켜지면 전달된다. 설계 §5.2의 값이다. */
    private static final int TTL_SECONDS = 86400;

    /** FCM·APNs는 보통 수백 ms 안에 답한다. 넘으면 실패로 보고 대기줄의 재시도(5분 뒤)에 맡긴다. */
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final nl.martijndwars.webpush.PushService pushService;

    WebPushSender(nl.martijndwars.webpush.PushService pushService) {
        this.pushService = pushService;
    }

    int send(PushSubscription subscription, String payloadJson) {
        try {
            nl.martijndwars.webpush.Notification notification =
                    nl.martijndwars.webpush.Notification.builder()
                            .endpoint(subscription.getEndpoint())
                            .userPublicKey(subscription.getP256dh())
                            .userAuth(subscription.getAuth())
                            .payload(payloadJson)
                            .ttl(TTL_SECONDS)
                            .build();
            // 요청 전체 상한. 연결 뒤 응답을 끝없이 미루는 호스트도 끊는다(연결 타임아웃만으로는 못 막는다).
            CompletableFuture<HttpResponse<Void>> pending = pushService.sendAsync(notification);
            try {
                return pending.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).statusCode();
            } catch (TimeoutException e) {
                pending.cancel(true);
                throw e;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("웹 푸시 발송이 중단됐다", e);
        } catch (Exception e) {
            // 라이브러리가 checked Exception을 통째로 던진다. 채널이 재시도를 판단하게 올린다.
            throw new IllegalStateException("웹 푸시 발송에 실패했다", e);
        }
    }
}
