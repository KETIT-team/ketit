package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

class NotificationPublisherChatTest {

    private final NotificationRepository notifications = mock(NotificationRepository.class);
    private final NotificationDeliveryRepository deliveries = mock(NotificationDeliveryRepository.class);
    private final NotificationChannel webPush = channel("WEB_PUSH", true);
    private final NotificationChannel sms = channel("SMS", true);
    private final NotificationTransportProperties properties = new NotificationTransportProperties(
            NotificationTransportProperties.Transport.RABBIT, 20, Duration.ofSeconds(1),
            Duration.ofSeconds(3), Duration.ofSeconds(10), List.of(Duration.ofSeconds(1)), 5);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final NotificationPublisher publisher = new NotificationPublisher(
            notifications, deliveries, List.of(sms, webPush), properties, events);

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
                new NotificationPublisher(notifications, deliveries, List.of(sms, unavailablePush),
                        properties, events);
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        inAppOnly.notifyChatMessage(7L, 12L, "새 메시지", "본문");

        verify(notifications).save(any());
        verify(deliveries, never()).save(any());
        verify(sms, never()).canSend(any());
    }

    @Test
    void consecutiveMessagesRefreshThePendingPushForTheRoom() {
        NotificationDelivery pending = pendingRow(Instant.parse("2026-09-23T00:00:00Z"));
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(deliveries.findByUserIdAndChannelAndDedupKey(7L, "WEB_PUSH", "CHAT_ROOM:12"))
                .thenReturn(Optional.of(pending));
        when(deliveries.refreshContent(any(), any(), any(), any())).thenReturn(1);

        publisher.notifyChatMessage(7L, 12L, "판매자님의 새 메시지", "가장 최근 메시지");

        // 갱신은 엔터티가 아니라 조건부 UPDATE로 한다(릴레이 삭제와 겹쳐도 호출자 트랜잭션이 깨지지 않게).
        verify(deliveries).refreshContent(PENDING_ID, "판매자님의 새 메시지", "가장 최근 메시지", "/chat/12");
        verify(deliveries, never()).save(any());
    }

    @Test
    void refreshThatMissesDeletedRowCreatesNewRow() {
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(deliveries.findByUserIdAndChannelAndDedupKey(7L, "WEB_PUSH", "CHAT_ROOM:12"))
                .thenReturn(Optional.of(pendingRow(Instant.parse("2026-09-23T00:00:00Z"))));
        // 찾은 뒤 릴레이가 지웠다.
        when(deliveries.refreshContent(any(), any(), any(), any())).thenReturn(0);

        publisher.notifyChatMessage(7L, 12L, "새 제목", "가장 최근 메시지");

        ArgumentCaptor<NotificationDelivery> created = ArgumentCaptor.forClass(NotificationDelivery.class);
        verify(deliveries).save(created.capture());
        assertThat(created.getValue().getBody()).isEqualTo("가장 최근 메시지");
        assertThat(created.getValue().getDedupKey()).isEqualTo("CHAT_ROOM:12");
    }

    @Test
    void chatRowWaitsCoalesceWindow() {
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(deliveries.findByUserIdAndChannelAndDedupKey(7L, "WEB_PUSH", "CHAT_ROOM:12"))
                .thenReturn(Optional.empty());
        Instant before = Instant.now();

        publisher.notifyChatMessage(7L, 12L, "제목", "본문");

        ArgumentCaptor<NotificationDelivery> delivery =
                ArgumentCaptor.forClass(NotificationDelivery.class);
        verify(deliveries).save(delivery.capture());
        assertThat(delivery.getValue().getNextAttemptAt())
                .isBetween(before.plusSeconds(3), Instant.now().plusSeconds(3).plusMillis(200));
    }

    @Test
    void chatRefreshDoesNotPostponeAttempt() {
        NotificationDelivery pending = pendingRow(Instant.parse("2026-09-23T00:00:03Z"));
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(deliveries.findByUserIdAndChannelAndDedupKey(7L, "WEB_PUSH", "CHAT_ROOM:12"))
                .thenReturn(Optional.of(pending));
        when(deliveries.refreshContent(any(), any(), any(), any())).thenReturn(1);

        publisher.notifyChatMessage(7L, 12L, "새 제목", "새 본문");

        // 갱신 쿼리는 내용만 바꾼다(next_attempt_at을 받지 않는다). DB 수준 확인은
        // NotificationDeliveryRepositoryTest#refreshContentKeepsNextAttemptAt.
        assertThat(pending.getNextAttemptAt()).isEqualTo(Instant.parse("2026-09-23T00:00:03Z"));
        verify(deliveries).refreshContent(PENDING_ID, "새 제목", "새 본문", "/chat/12");
    }

    @Test
    void chatMessageAfterRelayCreatesNewRow() {
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        // 릴레이가 기존 줄을 지웠으므로 조회가 비어 있다.
        when(deliveries.findByUserIdAndChannelAndDedupKey(7L, "WEB_PUSH", "CHAT_ROOM:12"))
                .thenReturn(Optional.empty());

        publisher.notifyChatMessage(7L, 12L, "제목", "본문");

        verify(deliveries).save(any());
    }

    @Test
    void smsRowTitleHasLabelButPushRowAndInboxDoNot() {
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        publisher.notify(7L, "PURCHASE_DONE", 123L, "결제가 완료되었습니다", "본문", "/trade/123");

        ArgumentCaptor<NotificationDelivery> rows = ArgumentCaptor.forClass(NotificationDelivery.class);
        verify(deliveries, org.mockito.Mockito.times(2)).save(rows.capture());
        for (NotificationDelivery row : rows.getAllValues()) {
            String expected = "SMS".equals(row.getChannel())
                    ? "[주문 #123] 결제가 완료되었습니다" : "결제가 완료되었습니다";
            assertThat(row.getTitle()).isEqualTo(expected);
        }
        assertThat(rows.getAllValues().get(0).getDeliveryKey())
                .isNotEqualTo(rows.getAllValues().get(1).getDeliveryKey())
                .matches("[0-9a-f-]{36}");
        ArgumentCaptor<Notification> inbox = ArgumentCaptor.forClass(Notification.class);
        verify(notifications).save(inbox.capture());
        assertThat(inbox.getValue().getTitle()).isEqualTo("결제가 완료되었습니다");
    }

    @Test
    void acceptedOfferGetsPriorityOneOthersZero() {
        when(notifications.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        publisher.notifyPush(7L, "OFFER_ACCEPTED", 1L, "수락", "본문", null);
        publisher.notifyPush(7L, "OFFER_REJECTED", 1L, "거절", "본문", null);

        ArgumentCaptor<NotificationDelivery> rows = ArgumentCaptor.forClass(NotificationDelivery.class);
        verify(deliveries, org.mockito.Mockito.times(2)).save(rows.capture());
        assertThat(rows.getAllValues().get(0).getPriority()).isEqualTo(1);
        assertThat(rows.getAllValues().get(1).getPriority()).isZero();
    }

    private static final long PENDING_ID = 99L;

    /** 대기 중인 채팅 줄. DB에서 읽은 것처럼 PK를 채운다. */
    private static NotificationDelivery pendingRow(Instant nextAttemptAt) {
        NotificationDelivery pending = NotificationDelivery.create(
                7L, "WEB_PUSH", null, "이전 제목", "이전 메시지", "/chat/12", "CHAT_ROOM:12", nextAttemptAt);
        org.springframework.test.util.ReflectionTestUtils.setField(pending, "id", PENDING_ID);
        return pending;
    }

    private static NotificationChannel channel(String name, boolean canSend) {
        NotificationChannel channel = mock(NotificationChannel.class);
        when(channel.name()).thenReturn(name);
        when(channel.canSend(any())).thenReturn(canSend);
        return channel;
    }
}
