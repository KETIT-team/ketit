package com.getit.notify;

import com.getit.notify.dto.NotificationBulkDeleteResponse;
import com.getit.notify.dto.NotificationItem;
import com.getit.notify.dto.NotificationListResponse;
import com.getit.notify.dto.NotificationReadResponse;
import com.getit.notify.dto.NotificationCountResponse;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.page.Cursor;
import com.getit.common.page.CursorCodec;
import com.getit.common.page.CursorPageRequest;
import com.getit.common.security.CurrentUserProvider;
import com.getit.common.time.Kst;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 알림함 읽기와 읽음 표시. 계약의 정본은 docs/api/account-api.md §7이고 규범 문장은
 * {@code ACC-NOTIF-001}이다.
 *
 * <p><b>이 영역은 알림을 만들지 않는다.</b> 저장은 결과 트랜잭션 안에서, SMS는 커밋 이후에
 * 이뤄지며 그 절차는 {@code AP-NOTIFY-001~003}과 {@code S15P21B105-23}이 소유한다.
 *
 * <p>목록 조회는 {@code read_at}을 쓰지 않는다 — 읽음은 명시적 호출로만 기록된다. 사용자가
 * 삭제한 알림은 물리 삭제하지 않고 {@code dismissed_at}으로 목록에서 제외한다.
 */
@Service
public class NotificationService {

    private final NotificationRepository notificationRepository;
    private final CurrentUserProvider currentUserProvider;
    private final CursorCodec cursorCodec;

    public NotificationService(
            NotificationRepository notificationRepository,
            CurrentUserProvider currentUserProvider,
            CursorCodec cursorCodec) {
        this.notificationRepository = notificationRepository;
        this.currentUserProvider = currentUserProvider;
        this.cursorCodec = cursorCodec;
    }

    /** 본인 알림 목록. 타인의 알림을 지정하는 파라미터가 없다 — 경로에 사용자 축이 없다. */
    @Transactional(readOnly = true)
    public NotificationListResponse list(boolean unreadOnly, NotificationCategory category, CursorPageRequest page) {
        Long userId = currentUserProvider.requireUserId();
        Cursor cursor = page.cursor();

        List<Notification> found = notificationRepository.findPage(
                userId,
                unreadOnly,
                category.name(),
                cursor == null ? null : cursor.createdAt(),
                cursor == null ? null : cursor.id(),
                org.springframework.data.domain.Limit.of(page.fetchSize()));

        // 한 건 더 읽어 다음 페이지 존재 여부를 판단한다. 그 한 건은 응답에 싣지 않는다.
        boolean hasNext = found.size() > page.limit();
        List<Notification> rows = hasNext ? found.subList(0, page.limit()) : found;

        String nextCursor = null;
        if (hasNext) {
            Notification last = rows.get(rows.size() - 1);
            nextCursor = cursorCodec.encode(new Cursor(last.getCreatedAt(), last.getId()));
        }
        return new NotificationListResponse(
                rows.stream().map(NotificationItem::of).toList(),
                nextCursor,
                hasNext,
                unreadCount(userId),
                unreadTransactionCount(userId),
                unreadChatCount(userId));
    }

    /**
     * 읽음 표시. <b>자연 멱등이다</b> — 이미 읽은 알림이면 아무것도 쓰지 않고 처음 읽은 시각을
     * 그대로 돌려준다({@code ACC-NOTIF-001}).
     *
     * <p>외부 호출이 없다. 읽음 처리가 SMS 재발송을 유발하지 않는다.
     */
    @Transactional
    public NotificationReadResponse markRead(Long notificationId) {
        Long userId = currentUserProvider.requireUserId();
        Notification notification = notificationRepository.findById(notificationId)
                .orElseThrow(NotificationErrors::notificationNotFound);
        // 타인의 알림은 403이다. 관리자도 예외가 아니다 — 남의 알림을 읽음으로 바꾸면 그 회원은
        // 못 본 알림을 읽은 것으로 본다.
        currentUserProvider.requireOwner(notification.getUserId());

        Instant readAt = notification.getReadAt();
        if (readAt == null) {
            Instant now = Kst.now();
            // 동시 요청이 와도 먼저 쓴 값이 남는다. 진 쪽은 아래에서 그 값을 다시 읽는다.
            notificationRepository.markReadIfUnread(notificationId, now);
            readAt = notificationRepository.findByIdAndUserId(notificationId, userId)
                    .orElseThrow(NotificationErrors::notificationNotFound)
                    .getReadAt();
        }
        return new NotificationReadResponse(
                notificationId,
                Kst.at(readAt),
                unreadCount(userId));
    }

    @Transactional
    public NotificationCountResponse markAllRead() {
        Long userId = currentUserProvider.requireUserId();
        notificationRepository.markAllRead(userId, Kst.now());
        return new NotificationCountResponse(unreadCount(userId));
    }

    @Transactional
    public NotificationCountResponse dismiss(Long notificationId) {
        Long userId = currentUserProvider.requireUserId();
        Notification notification = notificationRepository.findById(notificationId)
                .orElseThrow(NotificationErrors::notificationNotFound);
        if (!notification.getUserId().equals(userId)) {
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
        if (notification.getDismissedAt() == null) {
            notificationRepository.dismiss(notificationId, Kst.now());
        }
        return new NotificationCountResponse(unreadCount(userId));
    }

    /**
     * 읽은 알림 일괄 숨김({@code ACC-NOTIF-002}). 대상이 없어도 200이고 {@code deletedCount}가
     * 0이다 — 같은 요청을 반복해도 결과가 같다.
     */
    @Transactional
    public NotificationBulkDeleteResponse dismissAllRead() {
        Long userId = currentUserProvider.requireUserId();
        int deleted = notificationRepository.dismissAllRead(userId, Kst.now());
        return new NotificationBulkDeleteResponse(deleted, unreadCount(userId));
    }

    private long unreadCount(Long userId) {
        return notificationRepository.countByUserIdAndReadAtIsNullAndDismissedAtIsNull(userId);
    }

    private long unreadChatCount(Long userId) {
        return notificationRepository.countByUserIdAndTypeAndReadAtIsNullAndDismissedAtIsNull(
                userId, "CHAT_MESSAGE_RECEIVED");
    }

    private long unreadTransactionCount(Long userId) {
        return unreadCount(userId) - unreadChatCount(userId);
    }
}
