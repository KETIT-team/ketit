package com.getit.account;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 옛 사진 삭제가 트랜잭션 커밋 이후로 미뤄지는지 본다({@code ACC-PROF-006},
 * docs/api/account-api.md PUT/DELETE 부수 효과). {@code ProfileImageApiTest}는
 * {@code @SpringBootTest} + MockMvc로 전체 계약을 보지만, 거기서 커밋 실패를 강제하려면
 * 컨트롤러 계층 아래에 인위적인 실패 지점을 심어야 한다. 이 테스트는 {@code UserImageStorageTest}의
 * {@code 트랜잭션이_롤백되면_방금_쓴_파일을_지운다}와 같은 방법 — {@code TransactionSynchronizationManager}를
 * 직접 다루어 커밋과 롤백 각각을 재현한다 — 을 서비스 레이어에 그대로 적용한, Mockito 단위 테스트다.
 */
class ProfileImageServiceTest {

    private static final long USER_ID = 1L;

    private final UserRepository userRepository = mock(UserRepository.class);
    private final UserImageStorage storage = mock(UserImageStorage.class);
    private final com.getit.common.security.CurrentUserProvider currentUserProvider =
            mock(com.getit.common.security.CurrentUserProvider.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ProfileImageService service =
            new ProfileImageService(userRepository, storage, currentUserProvider, transactionManager);

    @Test
    void 사진_변환은_트랜잭션을_열기_전에_끝난다() {
        // 변환은 수백 ms~수 초다. 트랜잭션 안에서 하면 그동안 DB 연결을 쥐어, 느린 업로드 몇 개로
        // 연결 풀(기본 30)이 마른다(backend/CLAUDE.md 운영 제약).
        User user = User.signUp("order@profile-image.test", "hash", "순서");
        when(currentUserProvider.requireUserId()).thenReturn(USER_ID);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));
        MockMultipartFile image = new MockMultipartFile("image", "photo.jpg", "image/jpeg", new byte[]{1});
        when(storage.convert(image)).thenReturn(new byte[]{9});

        service.upload(image);

        InOrder order = inOrder(storage, transactionManager);
        order.verify(storage).convert(image);
        order.verify(transactionManager).getTransaction(any());
        order.verify(storage).write(anyString(), eq(new byte[]{9}));
    }

    @Test
    void 교체가_롤백되면_옛_파일이_지워지지_않는다() {
        User user = User.signUp("owner@profile-image.test", "hash", "사진주인");
        user.changeProfileImageKey("old-key");
        when(currentUserProvider.requireUserId()).thenReturn(USER_ID);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.upload(new MockMultipartFile("image", "photo.jpg", "image/jpeg", new byte[]{1}));

            // 커밋 전에는 실행되지 않는다 — afterCommit으로 미뤄 등록만 된 상태다.
            verify(storage, never()).deleteQuietly(eq("old-key"));

            for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        // 롤백되면 afterCommit이 아예 호출되지 않으므로 옛 파일이 살아남는다.
        verify(storage, never()).deleteQuietly(eq("old-key"));
    }

    @Test
    void 교체가_커밋되면_그제서야_옛_파일을_지운다() {
        User user = User.signUp("owner2@profile-image.test", "hash", "사진주인2");
        user.changeProfileImageKey("old-key-2");
        when(currentUserProvider.requireUserId()).thenReturn(USER_ID);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.upload(new MockMultipartFile("image", "photo.jpg", "image/jpeg", new byte[]{1}));
            verify(storage, never()).deleteQuietly(eq("old-key-2"));

            for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCommit();
                synchronization.afterCompletion(TransactionSynchronization.STATUS_COMMITTED);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(storage).deleteQuietly(eq("old-key-2"));
    }

    @Test
    void 삭제가_롤백되면_파일이_지워지지_않는다() {
        User user = User.signUp("owner3@profile-image.test", "hash", "사진주인3");
        user.changeProfileImageKey("del-key");
        when(currentUserProvider.requireUserId()).thenReturn(USER_ID);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        TransactionSynchronizationManager.initSynchronization();
        try {
            service.delete();
            verify(storage, never()).deleteQuietly(eq("del-key"));

            for (TransactionSynchronization synchronization
                    : TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(storage, never()).deleteQuietly(eq("del-key"));
    }

    @Test
    void 활성_트랜잭션이_없으면_즉시_지운다() {
        User user = User.signUp("owner4@profile-image.test", "hash", "사진주인4");
        user.changeProfileImageKey("old-key-4");
        when(currentUserProvider.requireUserId()).thenReturn(USER_ID);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(user));

        service.upload(new MockMultipartFile("image", "photo.jpg", "image/jpeg", new byte[]{1}));

        verify(storage).deleteQuietly(eq("old-key-4"));
    }
}
