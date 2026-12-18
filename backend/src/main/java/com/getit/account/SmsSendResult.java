package com.getit.account;

/**
 * 솔라피 발송 한 번의 결과. HTTP 응답을 받은 경우만 이 타입으로 나뉜다 — 연결·시간초과·5xx는
 * {@link RuntimeException}이며 접수 여부를 모르는 상태다.
 *
 * <p>셋을 가르는 이유는 호출자의 다음 행동이 다르기 때문이다. 접수는 끝, 제한은 잠시 뒤 다시,
 * 거절은 다시 보내도 같은 결과이므로 재시도하지 않는다.
 */
public sealed interface SmsSendResult {

    /** {@code statusCode=2000}. 이통사 도달이 아니라 접수다. */
    record Accepted(String messageId) implements SmsSendResult {
    }

    /** {@code statusCode=1069}. 계정의 발송 속도 제한에 걸렸다. 시간이 지나면 풀린다. */
    record RateLimited() implements SmsSendResult {
    }

    /** 그 밖의 statusCode. 미등록 발신번호·잔액 부족·수신 거부 등 재시도로 풀리지 않는다. */
    record Rejected(String statusCode, String statusMessage) implements SmsSendResult {
    }
}
