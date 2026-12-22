package com.getit.notify;

import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * 브라우저 푸시 서비스의 주소인지. 정본은 {@code ACC-PUSH-001}이고 목록의 근거는
 * docs/integrations/web-push-contract.md "허용하는 푸시 서비스"다.
 *
 * <p><b>서버가 이 주소로 직접 요청을 보낸다.</b> https이기만 하면 받아 주면 회원이 서버를 시켜
 * 내부망이나 남의 서버를 부를 수 있다. 막을 주소를 늘어놓지 않고 보낼 곳만 적는다 — 내부 주소는
 * 표기가 많고 도메인이 내부 IP를 가리키게 만들 수도 있어 금지 목록은 새는 곳이 남는다.
 */
final class PushEndpoints {

    /** 크롬과 크로뮴 계열. 같은 도메인에 저장소 같은 다른 서비스도 있어 호스트를 통째로 적는다. */
    private static final String FCM = "fcm.googleapis.com";

    /** 파이어폭스, 사파리, 엣지. 지역마다 앞부분이 다르거나 바뀔 수 있어 뒷부분만 본다. */
    private static final List<String> SUFFIXES = List.of(
            ".push.services.mozilla.com",
            ".push.apple.com",
            ".notify.windows.com");

    private PushEndpoints() {
    }

    static boolean isAllowed(String endpoint) {
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException e) {
            return false;
        }
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) {
            return false;
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return FCM.equals(host) || SUFFIXES.stream().anyMatch(host::endsWith);
    }
}
