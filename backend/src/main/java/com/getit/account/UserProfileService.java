package com.getit.account;

import com.getit.account.dto.MyProfileResponse;
import com.getit.account.dto.PublicProfileResponse;
import com.getit.account.dto.UpdateProfileRequest;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.security.CurrentUserProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 프로필 조회와 닉네임 변경. 계약의 정본은 docs/api/account-api.md §4이고 규범 문장은
 * {@code ACC-PROF-001~005}·{@code ACC-SANCT-001}·{@code ACC-SANCT-004}다.
 *
 * <p><b>표현이 두 개고 타입도 두 개다</b>(§1.6). 공개 조회는 일곱 필드만 담은
 * {@link PublicProfileResponse}, 본인·관리자 조회는 {@link MyProfileResponse}다. 같은 응답에서
 * 요청자 신원에 따라 필드를 빼지 않는다({@code ACC-PROF-004}).
 *
 * <p><b>{@code review_score}·{@code seller_status}·{@code sell_suspended_until}을 쓰는 경로가
 * 여기 없다</b>({@code ACC-PROF-003}, {@code ACC-SANCT-001}). 평점은 리뷰 작성이, 제재 상태는
 * 분쟁 판정과 만료 스케줄러가 소유한다. 관리자 조회도 아무 상태도 바꾸지 않는다.
 */
@Service
public class UserProfileService {

    private final UserRepository userRepository;
    private final ProfileAggregateReader aggregateReader;
    private final CurrentUserProvider currentUserProvider;

    public UserProfileService(
            UserRepository userRepository,
            ProfileAggregateReader aggregateReader,
            CurrentUserProvider currentUserProvider) {
        this.userRepository = userRepository;
        this.aggregateReader = aggregateReader;
        this.currentUserProvider = currentUserProvider;
    }

    /** 본인 조회. 경로에 사용자 식별자가 없으므로 타인을 지정할 방법이 없다. */
    @Transactional(readOnly = true)
    public MyProfileResponse myProfile() {
        return toMyProfile(requireUser(currentUserProvider.requireUserId()));
    }

    /**
     * 관리자의 임의 회원 조회. {@code ACC-PROF-004}가 정한 "{@code ADMIN}은 본인 조회와 같은
     * 항목 집합을 임의 회원에 대해 받는다"를 성립시키는 유일한 경로다.
     *
     * <p>역할 검사는 {@link com.getit.common.security.SecurityConfig}의 {@code /api/admin/**}
     * 규칙이 이미 한다 — {@code USER}의 호출은 여기 닿기 전에 403이다.
     */
    @Transactional(readOnly = true)
    public MyProfileResponse profileForAdmin(Long userId) {
        return toMyProfile(requireUser(userId));
    }

    /**
     * 공개 조회. <b>인증이 필요하지 않고 소유 조건도 없다</b> — 토큰이 없어도 401이 아니고
     * 타인을 조회해도 403이 아니다({@code ACC-PROF-004}). 없는 회원만 404다.
     */
    @Transactional(readOnly = true)
    public PublicProfileResponse publicProfile(Long userId) {
        User user = requireUser(userId);
        return PublicProfileResponse.of(user, aggregateReader.cancelledOrderCount(user.getId()));
    }

    /**
     * 닉네임 변경. {@code version} 불일치는 409이며 <b>어떤 상태도 바꾸지 않는다</b>.
     *
     * <p>제재 상태는 이 변경을 막지 않는다 — 닉네임 변경은 {@code AP-ORDER-006}이 금지한
     * 판매자 행위가 아니다.
     */
    @Transactional
    public MyProfileResponse changeNickname(UpdateProfileRequest request) {
        User user = requireUser(currentUserProvider.requireUserId());
        requireVersion(request.version(), user);

        String nickname = request.nickname();
        // 같은 값이면 아무것도 바꾸지 않는다 — version도 그대로다(§4 부수 효과 2). 폼을 열어
        // 고치지 않고 저장하는 것이 정상 사용이고, 그때마다 version을 올리면 다른 화면이
        // 들고 있던 토큰이 이유 없이 무효가 된다.
        if (!nickname.equals(user.getNickname())) {
            if (userRepository.existsByNicknameAndIdNot(nickname, user.getId())) {
                throw AuthErrors.nicknameDuplicate();
            }
            user.changeNickname(nickname);
            try {
                // 검사와 UPDATE 사이에 다른 요청이 같은 닉네임을 차지할 수 있다.
                // ux_user_nickname이 최종 판정자이므로 위반을 409로 되돌린다.
                userRepository.flush();
            } catch (DataIntegrityViolationException e) {
                throw AuthErrors.nicknameDuplicate();
            }
        }
        return toMyProfile(user);
    }

    private User requireUser(Long userId) {
        return userRepository.findById(userId).orElseThrow(ProfileErrors::userNotFound);
    }

    private MyProfileResponse toMyProfile(User user) {
        return MyProfileResponse.of(
                user,
                aggregateReader.cancelledOrderCount(user.getId()),
                aggregateReader.reactivationPendingListingCount(user.getId()));
    }

    /** 누락은 400 {@code VERSION_REQUIRED}, 불일치는 409 {@code VERSION_CONFLICT}다(§1.4). */
    private static void requireVersion(Integer requested, User user) {
        if (requested == null) {
            throw ApiException.of(ErrorCode.VERSION_REQUIRED);
        }
        if (requested != user.getVersion()) {
            throw ApiException.of(ErrorCode.VERSION_CONFLICT);
        }
    }
}
