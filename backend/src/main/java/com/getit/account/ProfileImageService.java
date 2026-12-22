package com.getit.account;

import com.getit.account.dto.ProfileImageResponse;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.security.CurrentUserProvider;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

/**
 * 프로필 사진 등록·교체·삭제·조회({@code ACC-PROF-006}). 계약의 정본은 docs/api/account-api.md다.
 *
 * <p><b>교체는 새 키를 발급한다.</b> 같은 키에 덮어쓰면 캐시가 옛 사진을 계속 보여준다. 키가
 * 바뀌면 주소가 바뀌므로 조회에 긴 캐시를 걸어도 안전하다.
 *
 * <p><b>파일 쓰기 순서가 중요하다.</b> 새 파일을 먼저 쓰고 DB를 갱신한 뒤 옛 파일을 지운다.
 * 옛 파일을 먼저 지우면 DB가 실패했을 때 사진이 사라진다.
 */
@Service
public class ProfileImageService {

    private final UserRepository userRepository;
    private final UserImageStorage storage;
    private final CurrentUserProvider currentUserProvider;
    private final TransactionTemplate inTransaction;

    public ProfileImageService(
            UserRepository userRepository,
            UserImageStorage storage,
            CurrentUserProvider currentUserProvider,
            PlatformTransactionManager transactionManager) {
        this.userRepository = userRepository;
        this.storage = storage;
        this.currentUserProvider = currentUserProvider;
        this.inTransaction = new TransactionTemplate(transactionManager);
    }

    /**
     * 사진 변환을 <b>트랜잭션을 열기 전에</b> 끝낸다. 변환은 수백 ms~수 초라 안에서 하면 그동안 DB
     * 연결을 쥐고, 가상 스레드에서는 연결 풀이 사실상 유일한 동시성 상한이라 느린 업로드 몇 개로 풀이
     * 마른다(backend/CLAUDE.md 운영 제약). 트랜잭션은 파일 쓰기와 키 갱신만 감싼다.
     */
    public ProfileImageResponse upload(MultipartFile image) {
        Long userId = currentUserProvider.requireUserId();
        byte[] jpeg = storage.convert(image);
        return inTransaction.execute(status -> {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> ApiException.of(ErrorCode.NOT_FOUND));
            String previousKey = user.getProfileImageKey();
            String newKey = UUID.randomUUID().toString();

            storage.write(newKey, jpeg);
            user.changeProfileImageKey(newKey);
            userRepository.saveAndFlush(user);
            deleteAfterCommit(previousKey);

            return new ProfileImageResponse(ProfileImageResponse.urlOf(newKey), user.getVersion());
        });
    }

    /**
     * 사진이 없어도 204다 — 두 번 누른 사용자에게 오류를 보여줄 이유가 없다.
     *
     * <p>{@code version}을 올리지 않는다(account-api.md DELETE 계약). 세터가 아니라
     * {@link UserRepository#clearProfileImageKey}로 지우는 이유가 그것이다.
     */
    @Transactional
    public void delete() {
        User user = requireCurrentUser();
        String key = user.getProfileImageKey();
        if (key == null) {
            return;
        }
        userRepository.clearProfileImageKey(user.getId());
        deleteAfterCommit(key);
    }

    /**
     * 옛 파일 삭제를 커밋 이후로 미룬다({@code UserImageStorage.store}의 롤백 정리 훅과 대칭).
     * 커밋 전에 지우면, 커밋이 실패해 {@code profile_image_key}가 옛 키로 되돌아가도 파일은
     * 이미 사라진 채라 그 주소가 영구히 깨진다. 활성 트랜잭션이 없는 호출(단위 테스트 등)에서는
     * 미룰 커밋이 없으므로 바로 지운다.
     */
    private void deleteAfterCommit(String key) {
        if (key == null) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            storage.deleteQuietly(key);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                storage.deleteQuietly(key);
            }
        });
    }

    /**
     * 키로 회원을 먼저 찾고 그다음 파일을 읽는다. 키에서 파일 경로를 바로 만들면 DB에서
     * 지운 사진이 파일만으로 계속 열린다 — 삭제의 정본은 컬럼이다.
     */
    @Transactional(readOnly = true)
    public Resource readByKey(String key) {
        User owner = userRepository.findByProfileImageKey(key)
                .orElseThrow(ProfileImageService::notFound);
        try {
            return storage.read(owner.getProfileImageKey());
        } catch (ApiException e) {
            // 회원은 이 키를 갖고 있는데 파일이 그새 지워진 경우(정리 작업과의 경합).
            // storage.read()의 일반 NOT_FOUND가 아니라 이 엔드포인트가 문서화한 코드로 통일한다.
            throw notFound();
        }
    }

    private User requireCurrentUser() {
        return userRepository.findById(currentUserProvider.requireUserId())
                .orElseThrow(() -> ApiException.of(ErrorCode.NOT_FOUND));
    }

    /** account-api.md §"GET /api/user-images/{key}" — 존재 은닉을 겸하는 전용 코드. */
    private static ApiException notFound() {
        return ApiException.of(HttpStatus.NOT_FOUND, "USER_IMAGE_NOT_FOUND", "요청한 사진을 찾을 수 없습니다.");
    }
}
