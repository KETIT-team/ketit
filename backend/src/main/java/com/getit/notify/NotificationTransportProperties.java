package com.getit.notify;

import java.time.Duration;
import java.util.List;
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
 * @param consumerBackoff 소비자가 DB 같은 기반 장애로 메시지를 처리하지 못했을 때 큐로 돌려보내기 전에
 *     기다리는 시간. 연속 실패마다 다음 값으로 넘어가고 마지막 값에서 멈춘다({@link ConsumerBackoff})
 * @param pushConcurrency 웹 푸시를 동시에 몇 건 보내는가(푸시 큐 소비자 수). 문자는 이 값과 무관하게 1이다
 */
@ConfigurationProperties("getit.notification")
public record NotificationTransportProperties(
        @DefaultValue("RABBIT") Transport transport,
        @DefaultValue("20") int relayBatch,
        @DefaultValue("PT1S") Duration relayTick,
        @DefaultValue("PT3S") Duration chatCoalesceWindow,
        @DefaultValue("PT10S") Duration confirmTimeout,
        @DefaultValue({"PT1S", "PT2S", "PT5S"}) List<Duration> consumerBackoff,
        @DefaultValue("5") int pushConcurrency) {

    public NotificationTransportProperties {
        if (pushConcurrency < 1) {
            throw new IllegalArgumentException("push-concurrency는 1 이상이어야 한다: " + pushConcurrency);
        }
    }

    public enum Transport {
        DB, RABBIT
    }
}
