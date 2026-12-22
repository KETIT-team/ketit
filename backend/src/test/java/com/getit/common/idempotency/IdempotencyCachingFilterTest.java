package com.getit.common.idempotency;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

/**
 * 멱등 필터의 본문 상한. 이 필터는 인증보다 먼저 본문을 메모리에 올리므로, 상한이 없으면 로그인하지 않은
 * 사람이 헤더 하나로 서버 메모리를 채울 수 있다.
 */
class IdempotencyCachingFilterTest {

    private final IdempotencyCachingFilter filter = new IdempotencyCachingFilter(new ObjectMapper());

    @Test
    @DisplayName("상한을 넘는 본문은 끝까지 읽지 않고 413으로 끝낸다")
    void rejectsOversizedBodyWithoutReadingItAll() throws Exception {
        AtomicInteger read = new AtomicInteger();
        MockHttpServletRequest request = request();
        // 길이를 알리지 않고 끝없이 보내는 요청(chunked). Content-Length만 보면 놓친다.
        MockHttpServletRequest endless = new MockHttpServletRequest(request.getMethod(), request.getRequestURI()) {
            @Override
            public ServletInputStream getInputStream() {
                return endlessBody(read);
            }
        };
        endless.addHeader(IdempotencyInterceptor.HEADER, "key-1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(endless, response, chain);

        assertThat(response.getStatus()).isEqualTo(413);
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).contains("PAYLOAD_TOO_LARGE");
        assertThat(chain.getRequest()).isNull();
        assertThat(read.get()).isLessThanOrEqualTo(CachedBodyHttpServletRequest.MAX_BODY_BYTES + 1);
    }

    @Test
    @DisplayName("상한까지는 그대로 통과하고 본문을 다시 읽을 수 있다")
    void passesBodyUpToTheLimit() throws Exception {
        MockHttpServletRequest request = request();
        byte[] body = new byte[CachedBodyHttpServletRequest.MAX_BODY_BYTES];
        request.setContent(body);
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isInstanceOf(CachedBodyHttpServletRequest.class);
        assertThat(chain.getRequest().getInputStream().readAllBytes()).hasSize(body.length);
    }

    private static MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/purchases");
        request.addHeader(IdempotencyInterceptor.HEADER, "key-1");
        return request;
    }

    /** 끝이 없는 본문. 시험이 무한히 돌지 않게 상한의 네 배에서 멈춘다. */
    private static ServletInputStream endlessBody(AtomicInteger read) {
        return new ServletInputStream() {
            @Override
            public int read() {
                return read.incrementAndGet() > 4 * CachedBodyHttpServletRequest.MAX_BODY_BYTES ? -1 : 'a';
            }

            @Override
            public boolean isFinished() {
                return false;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException();
            }
        };
    }
}
