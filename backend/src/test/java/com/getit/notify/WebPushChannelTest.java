package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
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
        PushSubscription first = PushSubscription.create(USER, "https://a", "k1", "a1");
        PushSubscription second = PushSubscription.create(USER, "https://b", "k2", "a2");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(first, second));
        when(sender.send(any(), anyString())).thenReturn(201);

        channel.send(USER, delivery());

        verify(sender, times(2)).send(any(), anyString());
    }

    @Test
    @DisplayName("410이면 그 구독을 지우고 예외를 던지지 않는다")
    void deletesGoneSubscription() {
        PushSubscription gone = PushSubscription.create(USER, "https://gone", "k", "a");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(gone));
        when(sender.send(any(), anyString())).thenReturn(410);

        channel.send(USER, delivery());

        verify(subscriptions).deleteIfPresent(gone.getId());
    }

    @Test
    @DisplayName("404면 그 구독을 지우고 예외를 던지지 않는다")
    void deletesNotFoundSubscription() {
        PushSubscription gone = PushSubscription.create(USER, "https://gone", "k", "a");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(gone));
        when(sender.send(any(), anyString())).thenReturn(404);

        channel.send(USER, delivery());

        verify(subscriptions).deleteIfPresent(gone.getId());
    }

    @Test
    @DisplayName("그 밖의 오류 상태코드는 예외로 올려 재시도를 유발한다")
    void throwsOnOtherFailure() {
        PushSubscription alive = PushSubscription.create(USER, "https://alive", "k", "a");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(alive));
        when(sender.send(any(), anyString())).thenReturn(503);

        assertThatThrownBy(() -> channel.send(USER, delivery()))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    @DisplayName("한 기기라도 성공하면 성공한 기기에 같은 알림을 재시도하지 않는다")
    void doesNotRetryWholeDeliveryAfterPartialSuccess() {
        PushSubscription delivered = PushSubscription.create(USER, "https://ok", "k1", "a1");
        PushSubscription failed = PushSubscription.create(USER, "https://fail", "k2", "a2");
        when(subscriptions.findByUserId(USER)).thenReturn(List.of(delivered, failed));
        when(sender.send(any(), anyString())).thenReturn(201, 503);

        channel.send(USER, delivery());

        verify(sender, times(2)).send(any(), anyString());
    }

    @Test
    @DisplayName("payload에 제목·본문·경로·태그를 담는다")
    void payloadCarriesTitleBodyPathTag() {
        PushSubscription alive = PushSubscription.create(USER, "https://alive", "k", "a");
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
