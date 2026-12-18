package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.getit.account.SmsSendResult;
import com.getit.account.SmsSender;
import com.getit.account.User;
import com.getit.account.UserRepository;
import com.getit.common.security.CorsProperties;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 문자 채널의 발송 가능 판정. 정본은 {@code ACC-PUSH-003}·{@code ACC-PHONE-004}다.
 *
 * <p>요점 둘. <b>설정 행이 없으면 꺼짐</b>이고, <b>인증된 번호가 없으면 보내지 않는다.</b>
 */
class SmsChannelTest {

    private static final Long USER = 7L;
    private static final Instant NOW = Instant.parse("2026-09-09T00:00:00Z");

    private final NotificationChannelSettingRepository settings =
            mock(NotificationChannelSettingRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final SmsSender smsSender = mock(SmsSender.class);
    private final CorsProperties cors = new CorsProperties(List.of("https://j15b105.p.ssafy.io"));

    private final SmsChannel channel = new SmsChannel(settings, users, smsSender, cors);

    @Test
    @DisplayName("설정 행이 없으면 보낼 수 없다")
    void offWhenNoSettingRow() {
        when(settings.findByUserIdAndChannel(USER, "SMS")).thenReturn(Optional.empty());

        assertThat(channel.canSend(USER)).isFalse();
        verifyNoInteractions(smsSender);
    }

    @Test
    @DisplayName("설정이 켜져 있어도 인증된 번호가 없으면 보낼 수 없다")
    void offWhenPhoneNotVerified() {
        when(settings.findByUserIdAndChannel(USER, "SMS"))
                .thenReturn(Optional.of(NotificationChannelSetting.of(USER, "SMS", true, NOW)));
        when(users.findById(USER)).thenReturn(Optional.empty());

        assertThat(channel.canSend(USER)).isFalse();
    }

    @Test
    @DisplayName("본문에 제목·본문과 경로 링크를 한 줄씩 담는다")
    void sendsTextWithLink() {
        User user = mock(User.class);
        when(user.getPhoneNumber()).thenReturn("01055556666");
        when(user.getPhoneVerifiedAt()).thenReturn(NOW);
        when(users.findById(USER)).thenReturn(Optional.of(user));

        when(smsSender.send(anyString(), anyString(), any()))
                .thenReturn(new SmsSendResult.Accepted("M1"));
        NotificationDelivery delivery = NotificationDelivery.create(
                USER, "SMS", 11L, "체결", "아이유 콘서트 1석", "/trade/9107", null, NOW);
        channel.send(USER, delivery);

        verify(smsSender).send("01055556666",
                "체결\n아이유 콘서트 1석\nhttps://j15b105.p.ssafy.io/trade/9107",
                delivery.getDeliveryKey());
    }

    @Test
    @DisplayName("경로가 없으면 링크 줄을 붙이지 않는다")
    void sendsTextWithoutLink() {
        User user = mock(User.class);
        when(user.getPhoneNumber()).thenReturn("01055556666");
        when(user.getPhoneVerifiedAt()).thenReturn(NOW);
        when(users.findById(USER)).thenReturn(Optional.of(user));

        when(smsSender.send(anyString(), anyString(), any()))
                .thenReturn(new SmsSendResult.Accepted("M1"));
        NotificationDelivery delivery = NotificationDelivery.create(
                USER, "SMS", 11L, "체결", "아이유 콘서트 1석", null, null, NOW);
        channel.send(USER, delivery);

        verify(smsSender).send("01055556666", "체결\n아이유 콘서트 1석", delivery.getDeliveryKey());
    }

    @Test
    @DisplayName("접수되지 않은 결과는 던진다 — 번호와 본문은 메시지에 없다")
    void throwsUnlessAccepted() {
        User user = mock(User.class);
        when(user.getPhoneNumber()).thenReturn("01055556666");
        when(user.getPhoneVerifiedAt()).thenReturn(NOW);
        when(users.findById(USER)).thenReturn(Optional.of(user));
        when(smsSender.send(anyString(), anyString(), any()))
                .thenReturn(new SmsSendResult.Rejected("3059", "미등록 발신번호"))
                .thenReturn(new SmsSendResult.RateLimited());
        NotificationDelivery delivery = NotificationDelivery.create(
                USER, "SMS", 11L, "체결", "아이유 콘서트 1석", null, null, NOW);

        assertThatThrownBy(() -> channel.send(USER, delivery))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("3059")
                .hasMessageNotContaining("01055556666")
                .hasMessageNotContaining("아이유");
        assertThatThrownBy(() -> channel.send(USER, delivery))
                .isInstanceOf(RuntimeException.class);
    }
}
