package com.getit.notify;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.util.function.Consumer;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * perf 하네스가 패키지 비공개인 {@link WebPushSender}를 목으로 바꾸게 해 주는 다리. 하네스는
 * {@code com.getit.notify.perf}에 있어 이 클래스를 직접 쓸 수 없으므로, 타입 수준 {@code @MockitoBean}을
 * 달아 둔 이 인터페이스를 구현하게 한다(빈 오버라이드는 테스트 클래스의 인터페이스도 읽는다).
 */
@MockitoBean(types = WebPushSender.class)
public interface PerfPushSenderMock {

    /** 발송기 호출마다 {@code onSend}에 구독을 넘기고 201을 돌려주게 스텁한다. 발송기 안에서 자도 된다. */
    static void install(ApplicationContext context, Consumer<PushSubscription> onSend) {
        WebPushSender sender = context.getBean(WebPushSender.class);
        when(sender.send(any(), anyString())).thenAnswer(call -> {
            onSend.accept(call.getArgument(0));
            return 201;
        });
    }
}
