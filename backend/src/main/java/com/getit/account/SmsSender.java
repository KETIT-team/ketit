package com.getit.account;

import java.time.Instant;
import java.util.Optional;

/**
 * SMS 한 통 발송. <b>DB 트랜잭션 밖에서만 부른다.</b>
 *
 * <p>제공자 연동의 정본은 {@code docs/integrations/solapi-sms-contract.md}이며, 여기서는
 * 알림 발송에 필요한 최소 접점만 선언한다. 키가 설정되면 {@link SolapiSmsSender}가 등록되고
 * {@link SmsSenderFallbackConfig 로깅 스텁}는 자동으로 물러난다.
 *
 * <p>이 인터페이스를 쓰는 곳은 거래 알림 채널({@link com.getit.notify.SmsChannel}) 하나다.
 * 휴대전화 인증은 SMS를 보내지 않는다 — 사용자가 OCTOMO 번호로 코드를 보내고 서버가 그것을
 * 조회한다(MO). 알림 SMS는 {@code ACC-PHONE-004}의 "인증된 번호에만 발송" 규칙을 따르며
 * {@link com.getit.contract.NotificationService}가 소유한다.
 */
public interface SmsSender {

    /**
     * @param phoneNumber 수신 번호(숫자만)
     * @param text        본문
     * @param deliveryKey 아웃박스 줄의 {@code delivery_key}. 솔라피 {@code customFields}에 실어
     *                    나중에 접수 여부를 조회하는 열쇠로 쓴다(솔라피에는 멱등키가 없다)
     * @return 접수·제한·거절. 응답을 받지 못한 HTTP 수준 실패(연결·시간초과·5xx)는
     *         {@link RuntimeException}이다 — 접수됐는지 모르는 상태이므로 호출자가 조회로 확인한다
     */
    SmsSendResult send(String phoneNumber, String text, String deliveryKey);

    /**
     * 이 발송 키로 이미 접수된 메시지가 있는지 묻는다. 발송 직후 비정상 종료한 뒤 중복 발송을
     * 피하려는 조회다.
     *
     * @param since 이 시각 이후의 메시지만 본다
     * @return 일치하는 메시지의 {@code messageId}. 없으면 비어 있다. HTTP 수준 실패는
     *         {@link RuntimeException}이다
     */
    Optional<String> findAccepted(String phoneNumber, Instant since, String deliveryKey);
}
