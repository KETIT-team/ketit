package com.getit.notify;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.Base64;
import nl.martijndwars.webpush.PushService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 응답하지 않는 푸시 서비스. 정본은 docs/integrations/web-push-contract.md의 "응답 처리"다.
 *
 * <p>대기줄은 한 줄씩 차례로 보낸다. 한 곳이 응답하지 않을 때 상한이 없으면 뒤에 선 알림이
 * 문자까지 전부 멈춘다.
 *
 * <p>운영과 같은 {@link WebPushConfig}로 발송기를 만들고 진짜 소켓에 붙인다. 가짜 발송기로는
 * 시간 제한이 실제로 걸려 있는지 알 수 없다. 키는 폐기된 검증용 쌍이다.
 */
class WebPushSenderTimeoutTest {

    private static final WebPushProperties PROPERTIES = new WebPushProperties(
            "BCE1z9Oi3ZtD-iVeyClm5Inib0p0JyMS3j-8x6zf6-7tB8LGtwkdrgBShUw22_N0eFQwrVJTb40Jx7RqeuUHDGo",
            "0_VWi7SefKJPtV9Vl5FzQCGgKL9Gx9u0QBl1F5GUES4",
            "https://push.test");

    @Test
    @DisplayName("연결만 받고 응답하지 않는 서버를 끝없이 기다리지 않는다")
    void givesUpOnUnresponsiveServer() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
                PushService pushService = new WebPushConfig().pushService(PROPERTIES)) {
            WebPushSender sender = new WebPushSender(pushService);
            PushSubscription subscription = PushSubscription.create(7L,
                    "http://127.0.0.1:" + silent.getLocalPort() + "/push", browserKey(),
                    Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]));

            assertTimeoutPreemptively(Duration.ofSeconds(15), () ->
                    assertThatThrownBy(() -> sender.send(subscription, "{}"))
                            .isInstanceOf(IllegalStateException.class)
                            .hasRootCauseInstanceOf(java.util.concurrent.TimeoutException.class));
        }
    }

    /** 브라우저가 주는 것과 같은 형식의 P-256 공개키(압축하지 않은 65바이트). */
    private static String browserKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        ECPublicKey key = (ECPublicKey) generator.generateKeyPair().getPublic();
        byte[] encoded = new byte[65];
        encoded[0] = 4;
        copy(key.getW().getAffineX(), encoded, 1);
        copy(key.getW().getAffineY(), encoded, 33);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(encoded);
    }

    private static void copy(BigInteger value, byte[] target, int offset) {
        byte[] bytes = value.toByteArray();
        int length = Math.min(bytes.length, 32);
        System.arraycopy(bytes, bytes.length - length, target, offset + 32 - length, length);
    }
}
