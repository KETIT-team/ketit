package com.getit.notify;

import java.nio.charset.StandardCharsets;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 큐로 나가는 발송 지시 1건. 정본은 설계 §6.1이다.
 *
 * <p>식별·라우팅 값은 헤더에, 제목·본문은 UTF-8 JSON 본문에 둔다. 한글을 헤더에 실으면 인코딩
 * 문제가 생기기 때문이다. {@code notificationId}·{@code path}는 NULL일 수 있고 헤더에서 빠진다.
 */
public record NotificationMessage(Long deliveryId, String deliveryKey, Long userId, String channel,
        Long notificationId, String title, String body, String path, int attemptCount) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static NotificationMessage from(NotificationDelivery row) {
        return new NotificationMessage(row.getId(), row.getDeliveryKey(), row.getUserId(),
                row.getChannel(), row.getNotificationId(), row.getTitle(), row.getBody(),
                row.getPath(), row.getAttemptCount());
    }

    public Message toAmqp(int amqpPriority) {
        MessageProperties props = new MessageProperties();
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        props.setPriority(amqpPriority);
        props.setMessageId(deliveryKey);
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding(StandardCharsets.UTF_8.name());
        putHeader(props, "deliveryId", deliveryId);
        putHeader(props, "deliveryKey", deliveryKey);
        putHeader(props, "userId", userId);
        putHeader(props, "channel", channel);
        putHeader(props, "notificationId", notificationId);
        putHeader(props, "path", path);
        props.setHeader("attemptCount", attemptCount);
        byte[] payload = JSON.writeValueAsString(new Content(title, body))
                .getBytes(StandardCharsets.UTF_8);
        return new Message(payload, props);
    }

    public static NotificationMessage fromAmqp(Message message) {
        MessageProperties props = message.getMessageProperties();
        Long attempt = longHeader(props, "attemptCount");
        JsonNode content = JSON.readTree(new String(message.getBody(), StandardCharsets.UTF_8));
        return new NotificationMessage(
                longHeader(props, "deliveryId"),
                requiredString(props, "deliveryKey"),
                requiredLong(props, "userId"),
                requiredString(props, "channel"),
                longHeader(props, "notificationId"),
                content.path("title").asString(),
                content.path("body").asString(),
                (String) props.getHeader("path"),
                attempt == null ? 0 : attempt.intValue());
    }

    private static void putHeader(MessageProperties props, String key, Object value) {
        if (value != null) {
            props.setHeader(key, value);
        }
    }

    private static String requiredString(MessageProperties props, String key) {
        Object value = props.getHeader(key);
        if (value == null) {
            throw new IllegalArgumentException("필수 헤더가 없다: " + key);
        }
        return value.toString();
    }

    private static Long requiredLong(MessageProperties props, String key) {
        Long value = longHeader(props, key);
        if (value == null) {
            throw new IllegalArgumentException("필수 헤더가 없다: " + key);
        }
        return value;
    }

    private static Long longHeader(MessageProperties props, String key) {
        Object value = props.getHeader(key);
        return value instanceof Number n ? n.longValue() : null;
    }

    private record Content(String title, String body) {
    }
}
