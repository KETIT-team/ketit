package com.getit.notify;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 알림 전송 방식과 릴레이 설정. 정본은 설계 §4.2·§7이다.
 *
 * <p>환경 변수 이름은 prefix에서 파생된다({@code GETIT_NOTIFICATION_TRANSPORT} 등).
 *
 * @param transport 전송 방식. {@code DB}면 기존 DB 폴링 일꾼이 발송하고, {@code RABBIT}이면 릴레이가 큐로 보낸다.
 * @param relayBatch 릴레이가 한 번에 큐로 넘기는 최대 건수
 * @param relayTick 릴레이 주기
 * @param chatCoalesceWindow 채팅 알림 합치기 창
 * @param confirmTimeout 퍼블리셔 컨펌 대기 한도
 */
@ConfigurationProperties("getit.notification")
public record NotificationTransportProperties(
        @DefaultValue("RABBIT") Transport transport,
        @DefaultValue("20") int relayBatch,
        @DefaultValue("PT1S") Duration relayTick,
        @DefaultValue("PT3S") Duration chatCoalesceWindow,
        @DefaultValue("PT10S") Duration confirmTimeout) {

    public enum Transport {
        DB, RABBIT
    }
}
