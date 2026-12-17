package com.getit.notify;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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

    /**
     * 요청 하나를 기다리는 상한. 문자 발송의 응답 대기와 같은 값이다.
     *
     * <p>대기줄을 한 줄씩 보내므로 한 곳이 응답하지 않으면 뒤의 알림이 문자까지 멈춘다.
     * 라이브러리가 {@code HttpRequest}를 안에서 만들어 요청 제한 시간을 넣을 자리가 없어서,
     * 비동기로 보내고 여기까지만 기다린다. 넘기면 요청을 취소하고 실패로 센다.
     */
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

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
            CompletableFuture<HttpResponse<Void>> response = pushService.sendAsync(notification);
            try {
                return response.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).statusCode();
            } finally {
                // 끝난 요청이면 아무 일도 하지 않는다. 시간을 넘긴 요청은 연결까지 정리한다.
                response.cancel(true);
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
