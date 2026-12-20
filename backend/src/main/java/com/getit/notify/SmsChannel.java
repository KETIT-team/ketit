package com.getit.notify;

import com.getit.account.SmsSendResult;
import com.getit.account.SmsSender;
import com.getit.account.User;
import com.getit.account.UserRepository;
import com.getit.common.security.CorsProperties;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 문자 채널. 정본은 {@code ACC-PUSH-003}·{@code ACC-PHONE-004}·{@code AP-NOTIFY-002}다.
 *
 * <p><b>기본이 꺼짐이다.</b> {@code notification_channel_setting}에 켜진 행이 있어야 보낸다.
 * 행이 없는 상태가 곧 꺼짐이므로 기본값을 코드에 적지 않는다.
 *
 * <p>인증된 번호가 없으면 보내지 않는다({@code ACC-PHONE-004}). 인증되지 않은 번호로 보내면
 * 그 번호의 소유자가 아닌 사람에게 거래 내용이 간다.
 */
@Component
class SmsChannel implements NotificationChannel {

    private final NotificationChannelSettingRepository settings;
    private final UserRepository users;
    private final SmsSender smsSender;
    private final CorsProperties corsProperties;

    SmsChannel(NotificationChannelSettingRepository settings, UserRepository users,
            SmsSender smsSender, CorsProperties corsProperties) {
        this.settings = settings;
        this.users = users;
        this.smsSender = smsSender;
        this.corsProperties = corsProperties;
    }

    @Override
    public String name() {
        return NotificationChannelSetting.SMS;
    }

    @Override
    public boolean canSend(Long userId) {
        boolean enabled = settings.findByUserIdAndChannel(userId, name())
                .map(NotificationChannelSetting::isEnabled)
                .orElse(false);
        return enabled && verifiedPhoneNumber(userId).isPresent();
    }

    @Override
    public void send(Long userId, NotificationDelivery delivery) {
        Optional<String> phoneNumber = verifiedPhoneNumber(userId);
        if (phoneNumber.isEmpty()) {
            // 판정과 발송 사이에 번호가 바뀐 경우다. 던지지 않는다 — 재시도해도 결과가 같다.
            return;
        }
        SmsSendResult result = smsSender.send(phoneNumber.get(),
                text(delivery.getTitle(), delivery.getBody(), delivery.getPath()),
                delivery.getDeliveryKey());
        if (!(result instanceof SmsSendResult.Accepted)) {
            // 번호·본문은 메시지에 싣지 않는다. 던지면 DB 방식 워커가 재시도를 판단한다.
            throw new IllegalStateException("문자가 접수되지 않았다: " + describe(result));
        }
    }

    private static String describe(SmsSendResult result) {
        if (result instanceof SmsSendResult.Rejected rejected) {
            return "statusCode=" + rejected.statusCode() + ", " + rejected.statusMessage();
        }
        return String.valueOf(result == null ? "응답 없음" : result.getClass().getSimpleName());
    }

    /** 인증된 번호. 번호가 없거나 인증되지 않았으면 비어 있다. */
    Optional<String> verifiedPhoneNumber(Long userId) {
        return users.findById(userId)
                .filter(user -> user.getPhoneVerifiedAt() != null)
                .map(User::getPhoneNumber);
    }

    /**
     * 문자 본문. 경로가 있으면 오리진을 붙여 링크 한 줄을 더한다.
     *
     * <p>오리진은 새 프로퍼티를 만들지 않고 {@code getit.cors.allowed-origins}의 첫 항목을 쓴다.
     * 그게 프론트엔드 오리진이고, 두 곳에 적으면 배포 도메인이 생길 때 한쪽만 바뀐다.
     */
    String text(String title, String body, String path) {
        String text = title + "\n" + body;
        if (path == null || path.isBlank()) {
            return text;
        }
        return text + "\n" + corsProperties.allowedOrigins().get(0) + path;
    }
}
