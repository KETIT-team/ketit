package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class NotificationPublisherChatTest {

    private final NotificationRepository notifications = mock(NotificationRepository.class);
    private final NotificationDeliveryRepository deliveries = mock(NotificationDeliveryRepository.class);
    private final NotificationChannel webPush = channel("WEB_PUSH", true);
    private final NotificationChannel sms = channel("SMS", true);
    private final NotificationPublisher publisher =
            new NotificationPublisher(notifications, deliveries, List.of(sms, webPush));

    @Test
    void chatMessageCreatesInAppNotificationAndWebPushOnly() {
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(deliveries.findByUserIdAndChannelAndDedupKey(7L, "WEB_PUSH", "CHAT_ROOM:12"))
                .thenReturn(Optional.empty());

        publisher.notifyChatMessage(7L, 12L, "판매자님의 새 메시지", "확인해 주세요");

        ArgumentCaptor<Notification> notification = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(notification.capture());
        assertThat(notification.getValue().getType()).isEqualTo("CHAT_MESSAGE_RECEIVED");
        assertThat(notification.getValue().getRefId()).isEqualTo(12L);

        ArgumentCaptor<NotificationDelivery> delivery =
                ArgumentCaptor.forClass(NotificationDelivery.class);
        verify(deliveries).save(delivery.capture());
        assertThat(delivery.getValue().getChannel()).isEqualTo("WEB_PUSH");
        assertThat(delivery.getValue().getPath()).isEqualTo("/chat/12");
        assertThat(delivery.getValue().getDedupKey()).isEqualTo("CHAT_ROOM:12");
        verify(sms, never()).canSend(any());
    }

    @Test
    void chatMessageWithoutPushSubscriptionStaysInAppOnly() {
        NotificationChannel unavailablePush = channel("WEB_PUSH", false);
        NotificationPublisher inAppOnly =
                new NotificationPublisher(notifications, deliveries, List.of(sms, unavailablePush));
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        inAppOnly.notifyChatMessage(7L, 12L, "새 메시지", "본문");

        verify(notifications).save(any());
        verify(deliveries, never()).save(any());
        verify(sms, never()).canSend(any());
    }

    @Test
    void consecutiveMessagesRefreshThePendingPushForTheRoom() {
        NotificationDelivery pending = NotificationDelivery.create(
                7L, "WEB_PUSH", null, "이전 제목", "이전 메시지", "/chat/12",
                "CHAT_ROOM:12", Instant.parse("2026-09-23T00:00:00Z"));
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(deliveries.findByUserIdAndChannelAndDedupKey(7L, "WEB_PUSH", "CHAT_ROOM:12"))
                .thenReturn(Optional.of(pending));
        when(deliveries.refresh(any(), eq("CHAT_ROOM:12"), eq("판매자님의 새 메시지"),
                eq("가장 최근 메시지"), eq("/chat/12"), any())).thenReturn(1);

        publisher.notifyChatMessage(7L, 12L, "판매자님의 새 메시지", "가장 최근 메시지");

        verify(deliveries, never()).save(any());
    }

    private static NotificationChannel channel(String name, boolean canSend) {
        NotificationChannel channel = mock(NotificationChannel.class);
        when(channel.name()).thenReturn(name);
        when(channel.canSend(any())).thenReturn(canSend);
        return channel;
    }
}
