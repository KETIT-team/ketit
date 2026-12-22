package com.getit.contract;

/**
 * 회원의 웹 푸시 구독(기기). 쓰기 소유자는 알림 영역이고 계정 영역이 부른다.
 *
 * <p>알림 영역이 계정 영역의 {@code User}를 읽으므로 계정이 알림 패키지를 직접 부르면 순환한다.
 */
public interface PushDeviceRegistry {

    /**
     * 그 회원의 구독을 전부 지운다. 호출자의 트랜잭션에 얹힌다.
     *
     * <p>비밀번호 재설정({@code ACC-AUTH-008})이 세션과 함께 부른다. 구독은 세션이 없어도 그 기기로
     * 알림을 계속 보내므로, 남기면 계정을 빼앗았던 브라우저에 알림이 계속 뜬다.
     *
     * @return 지운 행 수
     */
    int forgetAll(Long userId);
}
