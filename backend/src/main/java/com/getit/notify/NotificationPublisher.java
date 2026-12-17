package com.getit.notify;

import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 알림 발행. 계약의 정본은 {@link com.getit.contract.NotificationService}이고 규범 문장은
 * {@code AP-NOTIFY-001~003}·{@code ACC-PUSH-003}, 경계는 SEQ-13이다.
 *
 * <p>화면 경로({@code path})는 대기줄 줄뿐 아니라 알림함 원본에도 저장한다. 알림함에서 눌러도
 * 푸시를 눌렀을 때와 같은 화면으로 가야 하기 때문이다.
 *
 * <p><b>웹 알림 원본과 발송 대기줄 줄을 호출자의 트랜잭션 안에서 함께 저장한다.</b> 발송은
 * 여기서 하지 않는다 — {@link NotificationDeliveryWorker}가 커밋 뒤에 한다. 그래서 호출자는
 * 발송을 기다리지 않고, 롤백되면 알림도 대기줄도 남지 않는다.
 *
 * <p>이 클래스는 <b>호출자의 트랜잭션을 절대 깨뜨리지 않는다.</b> 승인 결과 확정 트랜잭션이
 * 알림 저장을 같은 트랜잭션에서 하므로(SEQ-04), 여기서 예외가 나가면 이미 카드에 청구된 돈에
 * 대응하는 주문·매물·에이전트 전이가 통째로 롤백된다. 그래서 본문을 컬럼 길이로 자른다.
 * 외부 호출이 아예 없으므로 삼킬 예외도 없다.
 */
@Service
public class NotificationPublisher implements com.getit.contract.NotificationService {

    /** ERD의 컬럼 길이. 넘치면 저장이 실패하고 호출자 트랜잭션이 함께 죽는다. */
    private static final int TITLE_MAX = 120;
    private static final int BODY_MAX = 500;
    private static final int PATH_MAX = 255;

    private final NotificationRepository notificationRepository;
    private final NotificationDeliveryRepository deliveryRepository;
    private final List<NotificationChannel> channels;

    public NotificationPublisher(NotificationRepository notificationRepository,
            NotificationDeliveryRepository deliveryRepository,
            List<NotificationChannel> channels) {
        this.notificationRepository = notificationRepository;
        this.deliveryRepository = deliveryRepository;
        this.channels = channels;
    }

    /**
     * {@inheritDoc}
     *
     * <p>{@code @Transactional}을 붙이지 않는다. 호출자의 트랜잭션에 그대로 얹혀야 롤백이
     * 알림까지 되돌린다({@code AP-NOTIFY-001}).
     */
    @Override
    public void notify(Long userId, String type, Long refId, String title, String body,
            String path) {
        String clippedTitle = clip(title, TITLE_MAX);
        String clippedBody = clip(body, BODY_MAX);
        String clippedPath = clip(path, PATH_MAX);

        Notification saved = notificationRepository.save(
                Notification.create(userId, type, refId, clippedTitle, clippedBody, clippedPath));

        Instant now = Instant.now();
        for (NotificationChannel channel : channels) {
            if (!channel.canSend(userId)) {
                // 보낼 수 없는 채널의 줄을 애초에 만들지 않는다. 만들면 일꾼이 집어서 지운다.
                continue;
            }
            enqueue(userId, channel.name(), saved.getId(),
                    clippedTitle, clippedBody, clippedPath, null, now);
        }
    }

    @Override
    public void notifyInApp(Long userId, String type, Long refId, String title, String body) {
        notificationRepository.save(Notification.create(
                userId, type, refId, clip(title, TITLE_MAX), clip(body, BODY_MAX), null));
    }

    @Override
    public void notifyChatMessage(Long userId, Long roomId, String title, String body) {
        pushOnly(userId, "CHAT_MESSAGE_RECEIVED", roomId, title, body,
                "/chat/" + roomId, "CHAT_ROOM:" + roomId);
    }

    /**
     * {@inheritDoc}
     *
     * <p>발행과 같은 이유로 {@code @Transactional}을 붙이지 않는다 — 방 읽음 트랜잭션에 얹힌다.
     */
    @Override
    public void markChatRoomRead(Long userId, Long roomId, Instant createdBefore) {
        notificationRepository.markChatRoomRead(userId, roomId, createdBefore, Instant.now());
    }

    /**
     * {@inheritDoc}
     *
     * <p>합치기 키를 받지 않는다. 채팅과 달리 건마다 다른 사건이라, 합치면 어느 건인지 알 수 없다.
     */
    @Override
    public void notifyPush(Long userId, String type, Long refId, String title, String body, String path) {
        pushOnly(userId, type, refId, title, body, path, null);
    }

    /**
     * 알림함에 한 건 남기고 <b>웹 푸시 줄만</b> 만든다.
     *
     * <p>{@link #notify}와 갈라지는 지점이 여기 하나다 — 회원이 켠 채널을 순회하지 않고
     * {@code WEB_PUSH} 하나만 고른다. 그래서 문자를 켠 회원에게도 이 경로의 소식은 문자로
     * 나가지 않는다.
     */
    private void pushOnly(Long userId, String type, Long refId, String title, String body,
            String path, String dedupKey) {
        String clippedTitle = clip(title, TITLE_MAX);
        String clippedBody = clip(body, BODY_MAX);
        String clippedPath = clip(path, PATH_MAX);
        Notification saved = notificationRepository.save(Notification.create(
                userId, type, refId, clippedTitle, clippedBody, clippedPath));

        channels.stream()
                .filter(channel -> WebPushChannel.WEB_PUSH.equals(channel.name()))
                .filter(channel -> channel.canSend(userId))
                .findFirst()
                .ifPresent(channel -> enqueue(userId, channel.name(), saved.getId(), clippedTitle,
                        clippedBody, clippedPath, dedupKey, Instant.now()));
    }

    /**
     * 대기줄에 한 줄 넣는다. {@code dedupKey}가 있고 같은 값의 줄이 이미 있으면 새로 만들지 않고
     * 그 줄의 내용만 최신으로 바꾼다 — 같은 키로 몰린 요청이 대기줄에 여러 줄로 쌓이지 않게 하기
     * 위해서다(예: 3단계 채팅 푸시가 방 하나에 온 연속 메시지를 한 줄로 합치는 용도).
     *
     * <p>3단계(채팅 푸시)가 이 메서드를 쓴다. 원본 알림이 없는 경우가 있어
     * {@code notificationId}는 {@code null}을 허용한다.
     *
     * <p><b>{@code dedupKey}를 넘길 때는 활성 트랜잭션 안에서 불러야 한다.</b> 갱신이 UPDATE라
     * 트랜잭션이 없으면 예외가 난다.
     */
    public void enqueue(Long userId, String channel, Long notificationId, String title,
            String body, String path, String dedupKey, Instant now) {
        String clippedPath = clip(path, PATH_MAX);
        if (dedupKey != null) {
            var existing = deliveryRepository
                    .findByUserIdAndChannelAndDedupKey(userId, channel, dedupKey);
            if (existing.isPresent() && deliveryRepository.refresh(existing.get().getId(), dedupKey,
                    clip(title, TITLE_MAX), clip(body, BODY_MAX), clippedPath, now) > 0) {
                return;
            }
            // 대기 중인 줄이 없거나, 조회한 뒤 발송이 끝나 사라졌다. 새로 만든다.
        }
        deliveryRepository.save(NotificationDelivery.create(userId, channel, notificationId,
                clip(title, TITLE_MAX), clip(body, BODY_MAX), clippedPath, dedupKey, now));
    }

    /**
     * 컬럼 길이로 자른다. 기준은 자바 {@code length()}(UTF-16 코드유닛)이고 MySQL은 문자를
     * 세므로 결과는 항상 컬럼보다 짧거나 같다 — <b>상한을 올리려면 컬럼도 같이 올려야 한다.</b>
     *
     * <p>자르는 위치가 이모지 같은 보충 문자 한가운데면 한 칸 앞에서 끊는다. 서로게이트 쌍의
     * 반쪽만 남으면 utf8mb4가 그 행을 거부하고, 호출자의 트랜잭션이 통째로 죽는다 — 이 클래스가
     * 하지 않겠다고 약속한 바로 그 일이다(취소 사유처럼 사용자 원문을 본문에 인용할 때 난다).
     */
    private static String clip(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(max - 1)) ? max - 1 : max;
        return value.substring(0, end);
    }
}
