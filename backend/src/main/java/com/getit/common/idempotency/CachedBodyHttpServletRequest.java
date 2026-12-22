package com.getit.common.idempotency;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * 본문을 미리 다 읽어 두는 요청 래퍼.
 *
 * <p>{@code ContentCachingRequestWrapper}는 <b>읽은 만큼만</b> 캐시하므로 쓸 수 없다.
 * 멱등 지문은 컨트롤러가 본문을 읽기 <b>전에</b> 계산돼야 하고, 그 뒤 컨트롤러도 같은 본문을
 * 다시 읽을 수 있어야 한다.
 */
public class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

    /**
     * 본문 상한. 멱등키를 받는 요청은 모두 짧은 JSON이라 1MB면 넉넉하다. 파일 업로드는 멱등키를 쓰지 않는다.
     */
    static final int MAX_BODY_BYTES = 1024 * 1024;

    private final byte[] body;

    /** @throws BodyTooLargeException 본문이 {@link #MAX_BODY_BYTES}를 넘을 때. 넘는 순간 읽기를 멈춘다 */
    public CachedBodyHttpServletRequest(HttpServletRequest request) throws IOException {
        super(request);
        // Content-Length는 보낸 쪽이 적은 값이고 chunked 요청에는 없다. 실제로 읽은 양으로 판정한다.
        this.body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new BodyTooLargeException();
        }
    }

    static final class BodyTooLargeException extends IOException {
    }

    public byte[] body() {
        return body;
    }

    @Override
    public ServletInputStream getInputStream() {
        ByteArrayInputStream source = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public boolean isFinished() {
                return source.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener readListener) {
                throw new UnsupportedOperationException("비동기 읽기를 지원하지 않습니다.");
            }

            @Override
            public int read() {
                return source.read();
            }
        };
    }

    @Override
    public BufferedReader getReader() {
        return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
    }
}
