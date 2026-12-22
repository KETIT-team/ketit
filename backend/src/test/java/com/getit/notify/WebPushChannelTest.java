package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * 웹 푸시 채널. 정본은 {@code ACC-PUSH-001}·{@code ACC-PUSH-002}와 설계 §5.3~§5.4다.
 *
 * <p>요점 셋. <b>구독이 없으면 보낼 수 없고</b>, <b>기기마다 한 번씩 보내고</b>,
 * <b>404·410은 그 구독을 지운다.</b>
 */
class WebPushChannelTest {

    private static final Long USER = 7L;
    private static final Instant NOW = Instant.parse("2026-09-09T00:00:00Z");

    private final PushSubscriptionRepository subscriptions = mock(PushSubscriptionRepository.class);
    private final WebPushSender sender = mock(WebPushSender.class);
    private final WebPushChannel channel =
            new WebPushChannel(subscriptions, sender, JsonMapper.builder().build());

    @Test
    @DisplayName("구독이 없으면 보낼 수 없다")
    void cannotSendWithoutSubscription() {
        when(subscriptions.existsByUserId(USER)).thenReturn(false);

        assertThat(channel.canSend(USER)).isFalse();
    }

    @Test
    @DisplayName("기기마다 한 번씩 보낸다")
    void sendsPerDevice() {
        PushSubscription first = PushSubscription.create(USER, "https://web.push.apple.com/a", "k1", "a1");
        PushSubscription second = PushSubscription.create(USER, "https://web.push.apple.com/b", "k2", "a2");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(first, second));
        when(sender.send(any(), anyString())).thenReturn(201);

        channel.send(USER, delivery());

        verify(sender, times(2)).send(any(), anyString());
    }

    @Test
    @DisplayName("410이면 그 구독을 지우고 예외를 던지지 않는다")
    void deletesGoneSubscription() {
        PushSubscription gone = PushSubscription.create(USER, "https://web.push.apple.com/gone", "k", "a");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(gone));
        when(sender.send(any(), anyString())).thenReturn(410);

        channel.send(USER, delivery());

        verify(subscriptions).deleteIfPresent(gone.getId(), "https://web.push.apple.com/gone");
    }

    @Test
    @DisplayName("404면 그 구독을 지우고 예외를 던지지 않는다")
    void deletesNotFoundSubscription() {
        PushSubscription gone = PushSubscription.create(USER, "https://web.push.apple.com/gone", "k", "a");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(gone));
        when(sender.send(any(), anyString())).thenReturn(404);

        channel.send(USER, delivery());

        verify(subscriptions).deleteIfPresent(gone.getId(), "https://web.push.apple.com/gone");
    }

    @Test
    @DisplayName("그 밖의 오류 상태코드는 예외로 올려 재시도를 유발한다")
    void throwsOnOtherFailure() {
        PushSubscription alive = PushSubscription.create(USER, "https://web.push.apple.com/alive", "k", "a");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(alive));
        when(sender.send(any(), anyString())).thenReturn(503);

        assertThatThrownBy(() -> channel.send(USER, delivery()))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("한 기기라도 성공하면 성공한 기기에 같은 알림을 재시도하지 않는다")
    void doesNotRetryWholeDeliveryAfterPartialSuccess() {
        PushSubscription delivered = PushSubscription.create(USER, "https://web.push.apple.com/ok", "k1", "a1");
        PushSubscription failed = PushSubscription.create(USER, "https://web.push.apple.com/fail", "k2", "a2");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(delivered, failed));
        when(sender.send(any(), anyString())).thenReturn(201, 503);

        channel.send(USER, delivery());

        verify(sender, times(2)).send(any(), anyString());
    }

    @Test
    @DisplayName("한 기기에서 예외가 나도 나머지 기기에는 보낸다")
    void keepsSendingAfterOneDeviceThrows() {
        PushSubscription broken = PushSubscription.create(USER, "https://web.push.apple.com/broken", "k1", "a1");
        PushSubscription alive = PushSubscription.create(USER, "https://web.push.apple.com/alive", "k2", "a2");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(broken, alive));
        when(sender.send(eq(broken), anyString())).thenThrow(new IllegalStateException("시간 초과"));
        when(sender.send(eq(alive), anyString())).thenReturn(201);

        // 한 기기에는 도착했으므로 던지지 않는다. 던지면 대기줄이 다시 보내 같은 알림이 두 번 간다.
        channel.send(USER, delivery());

        verify(sender).send(eq(alive), anyString());
    }

    @Test
    @DisplayName("모든 기기에서 예외가 나면 예외를 올려 재시도를 유발한다")
    void throwsWhenEveryDeviceThrows() {
        PushSubscription first = PushSubscription.create(USER, "https://web.push.apple.com/a", "k1", "a1");
        PushSubscription second = PushSubscription.create(USER, "https://web.push.apple.com/b", "k2", "a2");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(first, second));
        when(sender.send(any(), anyString())).thenThrow(new IllegalStateException("시간 초과"));

        assertThatThrownBy(() -> channel.send(USER, delivery())).isInstanceOf(IllegalStateException.class);

        verify(sender, times(2)).send(any(), anyString());
    }

    @Test
    @DisplayName("다른 주소로 넘기는 응답은 도착한 것으로 세지 않는다")
    void redirectIsNotDelivered() {
        PushSubscription alive = PushSubscription.create(USER, "https://web.push.apple.com/alive", "k", "a");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(alive));
        when(sender.send(any(), anyString())).thenReturn(307);

        assertThatThrownBy(() -> channel.send(USER, delivery())).isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("예전에 저장된 구독이라도 푸시 서비스 주소가 아니면 요청하지 않는다")
    void skipsStoredSubscriptionOutsidePushServices() {
        PushSubscription internal = PushSubscription.create(USER, "https://169.254.169.254/latest", "k1", "a1");
        PushSubscription alive = PushSubscription.create(USER, "https://web.push.apple.com/alive", "k2", "a2");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(internal, alive));
        when(sender.send(any(), anyString())).thenReturn(201);

        channel.send(USER, delivery());

        verify(sender, never()).send(eq(internal), anyString());
        verify(sender).send(eq(alive), anyString());
    }

    @Test
    @DisplayName("payload에 제목·본문·경로·태그를 담는다")
    void payloadCarriesTitleBodyPathTag() {
        PushSubscription alive = PushSubscription.create(USER, "https://web.push.apple.com/alive", "k", "a");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(alive));
        when(sender.send(any(), anyString())).thenReturn(201);

        channel.send(USER, delivery());

        verify(sender).send(alive,
                "{\"title\":\"체결\",\"body\":\"아이유 콘서트 1석\",\"path\":\"/trade/9107\",\"tag\":\"11\"}");
    }

    private static NotificationDelivery delivery() {
        return NotificationDelivery.create(
                USER, "WEB_PUSH", 11L, "체결", "아이유 콘서트 1석", "/trade/9107", null, NOW);
    }
}
