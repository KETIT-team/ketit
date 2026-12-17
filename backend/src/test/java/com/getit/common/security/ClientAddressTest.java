package com.getit.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * nginx 뒤에서 접속자 주소를 어떻게 읽는가. 로그인 시도 제한({@code ACC-AUTH-009})이 이 주소로 센다.
 *
 * <p>MockMvc는 톰캣을 거치지 않아 {@code application.yml}의 이 설정을 검사하지 못한다. 그래서 DB 없이
 * 톰캣만 띄운다.
 */
@SpringBootTest(classes = ClientAddressTest.Echo.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ImportAutoConfiguration({TomcatServletWebServerAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
        WebMvcAutoConfiguration.class})
class ClientAddressTest {

    @RestController
    static class Echo {
        @GetMapping("/address")
        String address(HttpServletRequest request) {
            return request.getRemoteAddr();
        }
    }

    @LocalServerPort
    private int port;

    @Test
    @DisplayName("nginx가 적어 준 실제 접속자 주소를 읽는다")
    void readsAddressFromProxy() throws Exception {
        assertThat(addressSeenFor("198.51.100.1")).isEqualTo("198.51.100.1");
    }

    /** nginx는 접속자가 보낸 헤더 뒤에 실제 주소를 덧붙인다. 앞의 값을 믿으면 요청마다 다른 사람인 척할 수 있다. */
    @Test
    @DisplayName("접속자가 헤더에 가짜 주소를 적어 보내도 실제 주소를 읽는다")
    void ignoresAddressWrittenByClient() throws Exception {
        assertThat(addressSeenFor("203.0.113.9, 198.51.100.1")).isEqualTo("198.51.100.1");
    }

    private String addressSeenFor(String forwardedFor) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/address"))
                    .header("X-Forwarded-For", forwardedFor).build(), BodyHandlers.ofString()).body();
        }
    }
}
