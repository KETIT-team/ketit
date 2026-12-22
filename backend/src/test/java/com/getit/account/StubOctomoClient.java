package com.getit.account;

import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import java.util.HashSet;
import java.util.Set;

/**
 * 통합 테스트용 OCTOMO 대역.
 *
 * <p>실제 제공자를 부르지 않는다 — 호출 예산이 유한하고(무료 월 10,000건) 테스트가 외부
 * 가용성에 묶이면 안 된다. {@link #deliver}로 "사용자가 문자를 보냈다"를 흉내 낸다.
 */
public class StubOctomoClient implements OctomoClient {

    private final Set<String> delivered = new HashSet<>();
    private int existsCalls;
    private boolean unavailable;

    /** 그 번호에서 그 본문의 문자가 도착했다고 친다. */
    public void deliver(String mobileNum, String text) {
        delivered.add(mobileNum + "|" + text);
    }

    /** 다음 조회 한 번은 제공자가 답하지 않는다. */
    public void failNextLookup() {
        unavailable = true;
    }

    public int existsCalls() {
        return existsCalls;
    }

    public void reset() {
        delivered.clear();
        unavailable = false;
        existsCalls = 0;
    }

    @Override
    public boolean messageExists(String mobileNum, String text) {
        existsCalls++;
        if (unavailable) {
            unavailable = false;
            throw ApiException.of(ErrorCode.PROVIDER_UNAVAILABLE);
        }
        return delivered.contains(mobileNum + "|" + text);
    }

    @Override
    public String qrCodeDataUrl(String text) {
        return "data:image/png;base64,STUB";
    }
}
