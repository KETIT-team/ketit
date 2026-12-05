package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;

class NotificationMessageTest {

    private static final String KEY = "11111111-2222-3333-4444-555555555555";

    @Test
    void roundTripsKoreanTitleAndNulls() {
        NotificationDelivery row = NotificationDelivery.create(7L, "WEB_PUSH", null,
                "새 가격 제안이 도착했어요", "안녕하세요 \"티켓\" 문의 ✨", null, null, Instant.now(), 1, KEY);

        NotificationMessage original = NotificationMessage.from(row);
        Message amqp = original.toAmqp(5);
        NotificationMessage back = NotificationMessage.fromAmqp(amqp);

        assertThat(back).isEqualTo(original);
        assertThat(back.notificationId()).isNull();
        assertThat(back.path()).isNull();
        assertThat(back.title()).isEqualTo("새 가격 제안이 도착했어요");
        assertThat(back.body()).isEqualTo("안녕하세요 \"티켓\" 문의 ✨");
        assertThat(amqp.getMessageProperties().getPriority()).isEqualTo(5);
        assertThat(amqp.getMessageProperties().getDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(amqp.getMessageProperties().getMessageId()).isEqualTo(KEY);
        assertThat(amqp.getMessageProperties().getContentType()).isEqualTo("application/json");
        assertThat(amqp.getMessageProperties().getContentEncoding()).isEqualTo("UTF-8");
        assertThat(amqp.getMessageProperties().getHeaders())
                .doesNotContainKeys("title", "body")
                .containsKeys("deliveryKey", "userId", "channel", "attemptCount");
    }

    @Test
    void roundTripsPresentOptionalFields() {
        NotificationDelivery row = NotificationDelivery.create(7L, "SMS", 99L, "t", "b", "/offers/1",
                null, Instant.now(), 0, "k-1");

        NotificationMessage back = NotificationMessage.fromAmqp(NotificationMessage.from(row).toAmqp(0));

        assertThat(back.notificationId()).isEqualTo(99L);
        assertThat(back.path()).isEqualTo("/offers/1");
        assertThat(back.channel()).isEqualTo("SMS");
        assertThat(back.attemptCount()).isZero();
    }

    private Message messageWithout(String header) {
        Message base = new NotificationMessage(1L, KEY, 7L, "WEB_PUSH", null, "t", "b", null, 2).toAmqp(0);
        base.getMessageProperties().getHeaders().remove(header);
        return new Message("{\"title\":\"t\",\"body\":\"b\"}".getBytes(StandardCharsets.UTF_8),
                base.getMessageProperties());
    }

    @Test
    void missingAttemptCountIsZero() {
        assertThat(NotificationMessage.fromAmqp(messageWithout("attemptCount")).attemptCount()).isZero();
    }

    @Test
    void missingRequiredHeaderThrowsIllegalArgument() {
        for (String header : new String[] {"deliveryKey", "userId", "channel"}) {
            assertThatThrownBy(() -> NotificationMessage.fromAmqp(messageWithout(header)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(header);
        }
    }
}
