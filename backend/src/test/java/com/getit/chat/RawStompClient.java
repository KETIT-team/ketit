package com.getit.chat;

import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;

/** 실제 HTTP 업그레이드/STOMP 프레임을 사용하여 인터셉터만 모킹한 테스트의 빈틈을 막는다. */
final class RawStompClient implements AutoCloseable, WebSocket.Listener {
    /**
     * 핸드셰이크와 프레임 대기에 쓰는 제한시간.
     *
     * <p>넉넉한 이유는 CI 때문이다. 배포 파이프라인이 프론트 빌드와 백엔드 테스트를
     * 병렬로 돌려서, 장비가 밀리면 핸드셰이크와 첫 프레임까지 10초를 넘긴다(빌드 109·137이
     * 같은 자리에서 실패했다). 이 단언이 지키려는 것은 "서버가 이 프레임을 보낸다"이지
     * "10초 안에 보낸다"가 아니므로, 기다리는 쪽을 늘린다.
     */
    private static final int AWAIT_TIMEOUT_SECONDS = 30;

    final BlockingQueue<String> frames = new LinkedBlockingQueue<>();
    final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private final StringBuilder partial = new StringBuilder();
    private final HttpClient client = HttpClient.newHttpClient();
    private WebSocket socket;
    private volatile boolean frozen;

    RawStompClient(int port) throws Exception {
        socket = client.newWebSocketBuilder().subprotocols("v12.stomp")
                .buildAsync(URI.create("ws://localhost:" + port + "/ws-chat"), this)
                .get(AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    void send(String frame) { socket.sendText(frame + "\0", true).join(); }
    void connect(String token) { connect(token, 0); }
    /** @param heartbeatMillis 이 간격으로 확인 신호를 주고받자고 요청한다. 0이면 쓰지 않는다 */
    void connect(String token, long heartbeatMillis) {
        send("CONNECT\naccept-version:1.2\nhost:localhost\nheart-beat:" + heartbeatMillis + "," + heartbeatMillis + "\n"
                + (token == null ? "" : "Authorization:Bearer " + token + "\n") + "\n");
    }
    void sendHeartbeat() { socket.sendText("\n", true).join(); }
    /** 네트워크가 말없이 끊긴 상태. 보내지도 읽지도 않고, 서버가 닫자고 해도 대답하지 않는다. */
    void freeze() { frozen = true; }
    String await(String prefix) throws Exception {
        List<String> seen = new ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            String frame = frames.poll(1, TimeUnit.SECONDS);
            if (frame == null) { continue; }
            if (frame.startsWith(prefix)) { return frame; }
            // 기대한 프레임이 아니면 버리되 무엇을 버렸는지는 남긴다 — 실패했을 때
            // "아무것도 안 왔다"와 "다른 게 왔다"를 구분할 수 없으면 원인을 못 찾는다.
            seen.add(frame.lines().findFirst().orElse(""));
        }
        // 연결 상태를 같이 남긴다. 서버가 ERROR를 보내고 닫았다면 1002(PROTOCOL_ERROR)로 닫힌다 —
        // 닫혔는데 ERROR가 없으면 서버가 프레임을 잃은 것이고, 열려 있으면 서버가 거부하지 않은 것이다.
        throw new AssertionError("STOMP " + prefix + " 프레임을 " + AWAIT_TIMEOUT_SECONDS
                + "초 안에 받지 못했습니다. 그동안 받은 프레임: " + seen + ", 연결: " + closeState());
    }
    private String closeState() {
        if (!closed.isDone()) { return "열림"; }
        try { return "닫힘(코드 " + closed.getNow(null) + ")"; }
        catch (Exception e) { return "오류로 닫힘(" + e.getCause() + ")"; }
    }
    @Override public void onOpen(WebSocket webSocket) { webSocket.request(1); }
    @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        partial.append(data);
        if (last) {
            String text = partial.toString();
            partial.setLength(0);
            for (String frame : text.split("\0")) {
                if (!frame.isBlank()) { frames.add(frame.stripLeading()); }
            }
        }
        if (!frozen) { ws.request(1); }
        return null;
    }
    @Override public CompletionStage<?> onClose(WebSocket ws, int status, String reason) {
        closed.complete(status);
        return null;
    }
    @Override public void onError(WebSocket ws, Throwable error) { closed.completeExceptionally(error); }
    @Override public void close() {
        socket.abort();
        client.close();
    }
}
