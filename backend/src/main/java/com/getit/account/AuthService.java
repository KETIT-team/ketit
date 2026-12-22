package com.getit.account;

import com.getit.account.dto.LoginRequest;
import com.getit.account.dto.LogoutResponse;
import com.getit.account.dto.MyProfileResponse;
import com.getit.account.dto.PasswordResetRequest;
import com.getit.account.dto.RefreshTokenRequest;
import com.getit.account.dto.SignupRequest;
import com.getit.account.dto.TokenResponse;
import com.getit.common.error.ApiException;
import com.getit.common.error.ErrorCode;
import com.getit.common.security.JwtProperties;
import com.getit.common.security.JwtTokenService;
import com.getit.common.security.Role;
import com.getit.common.time.Kst;
import com.getit.contract.PushDeviceRegistry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 회원가입과 세션. 계약의 정본은 docs/api/account-api.md §2이고 규범 문장은
 * {@code ACC-AUTH-001~007}이다.
 *
 * <p>이 클래스가 만드는 상태는 두 가지뿐이다 — {@code user} 1건(가입)과 {@code user_session}
 * 1건(로그인·갱신). 가입은 그 밖에 자기가 쓴 {@code phone_verification} 1건을 소진한다. 토큰의 발급·해석은 {@link JwtTokenService}가 이미 하며 여기서는
 * <b>저장과 폐기</b>만 한다.
 *
 * <p>외부 호출이 없어 {@code Idempotency-Key}도 {@code financial_operation} 마커도 없다.
 */
@Service
public class AuthService {

    /** 인증 티켓의 수명. 소유 확인 뒤 이 시간 안에 가입을 끝내야 한다. */
    static final Duration TICKET_TTL = Duration.ofMinutes(10);

    private final UserRepository userRepository;
    private final UserSessionRepository sessionRepository;
    private final PhoneVerificationRepository verificationRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService tokenService;
    private final JwtProperties jwtProperties;
    private final TransactionTemplate transactionTemplate;
    private final AutoLinkedAccountProvisioner autoLinkedAccountProvisioner;
    private final LoginAttemptLimit loginAttempts;
    private final PushDeviceRegistry pushDevices;

    /**
     * 존재하지 않는 이메일로 로그인했을 때 비교할 더미 해시.
     *
     * <p>계정이 없을 때 해시 비교를 건너뛰면 응답 시간 차이로 계정 존재를 알아낼 수 있다. 그래서
     * 같은 비용의 비교를 한 번 수행한 뒤 같은 401을 낸다({@code ACC-AUTH-003}).
     *
     * <p><b>상수로 박아 두지 않고 기동 시 만든다.</b> 손으로 적은 해시는 형식이 틀려도 조용히
     * {@code false}만 반환해서(BCrypt는 잘못된 해시에 경고 로그를 남기고 실패한다) 비교 비용이
     * 사라진 것을 아무도 알아채지 못한다. 실제 인코더로 만들면 비용 설정까지 같아진다.
     * 원문은 어디에도 남지 않는다.
     */
    private final String dummyHash;

    public AuthService(
            UserRepository userRepository,
            UserSessionRepository sessionRepository,
            PhoneVerificationRepository verificationRepository,
            PasswordEncoder passwordEncoder,
            JwtTokenService tokenService,
            JwtProperties jwtProperties,
            PlatformTransactionManager transactionManager,
            AutoLinkedAccountProvisioner autoLinkedAccountProvisioner,
            LoginAttemptLimit loginAttempts,
            PushDeviceRegistry pushDevices) {
        this.userRepository = userRepository;
        this.sessionRepository = sessionRepository;
        this.verificationRepository = verificationRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.jwtProperties = jwtProperties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.autoLinkedAccountProvisioner = autoLinkedAccountProvisioner;
        this.loginAttempts = loginAttempts;
        this.pushDevices = pushDevices;
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    /**
     * 가입. 이메일·닉네임이 이미 쓰이고 있으면 409이고 {@code user}를 만들지 않는다
     * ({@code ACC-AUTH-001}).
     *
     * <p>소유 확인을 마친 {@code SIGNUP} 목적의 인증 건이 있어야 한다. 그 번호를 회원에
     * 기록하고 건을 소진하므로 같은 티켓으로 두 번 가입할 수 없다.
     *
     * <p>액세스 토큰을 여기서 발급하지 않는다 — 가입 직후 클라이언트가
     * {@code POST /api/auth/login}을 부른다. 토큰 발급 경로를 하나로 두어 만료 계산과 실패
     * 처리를 한 곳에 모은다(account-api.md §2 signup).
     */
    public MyProfileResponse signUp(SignupRequest request) {
        // 이 두 트랜잭션 분리는 spring.jpa.open-in-view=false일 때만 안전하다
        // (application.yml). OSIV를 켜면 요청 하나가 영속성 컨텍스트 하나를 공유하므로,
        // 아래 (1)의 findById가 캐시에 올린 티켓을 (2)의 findByIdForUpdate가 그대로
        // 돌려준다 — 행은 잠그지만 인스턴스는 낡아 isConsumed()가 동시 가입 둘 모두에게
        // false를 준다. 같은 번호가 두 계정에 인증된 채 남고 ACC-PHONE-003이 깨진다.
        // 테스트로는 잡히지 않으니 플래그를 켜기 전에 여기를 먼저 고쳐야 한다.
        //
        // (1) 코드 대조를 <b>가입 트랜잭션 밖에서</b> 먼저 한 번 한다. 불일치는 check_count를
        // 한 칸 태우고 그 증가를 커밋해야 하는데(ACC-PHONE-002), 아래 가입 트랜잭션 안에서
        // 던지면 롤백이 증가를 지워 추측이 공짜가 된다 — 그러면 이 경로가 여섯 자리를
        // 무제한으로 두드리는 오라클이 된다. PhoneVerificationService.check와 같은 모양이다.
        if (Boolean.FALSE.equals(transactionTemplate.execute(
                status -> burnCheckUnlessCodeMatches(
                        request.phoneVerificationId(), request.code(),
                        VerificationPurpose.SIGNUP)))) {
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
        // (2) 원래의 가입 본문. 배타 잠금으로 티켓을 다시 읽고 소진한다.
        MyProfileResponse profile = transactionTemplate.execute(status -> createUser(request));

        // (3) 데모 계좌 자동 개설(S15P21B105-248). <b>가입이 커밋된 뒤다</b> — 외부 호출을
        // 트랜잭션 안에 넣지 않는다. 실패해도 가입은 성공이며 provision()이 스스로 삼킨다.
        autoLinkedAccountProvisioner.provision(profile.id());
        return profile;
    }

    private MyProfileResponse createUser(SignupRequest request) {
        Instant now = Kst.now();
        PhoneVerification ticket = requireVerifiedTicket(
                request.phoneVerificationId(), request.code(), VerificationPurpose.SIGNUP, now);

        if (userRepository.existsByEmail(request.email())) {
            throw AuthErrors.emailDuplicate();
        }
        if (userRepository.existsByNickname(request.nickname())) {
            throw AuthErrors.nicknameDuplicate();
        }
        if (userRepository.existsByPhoneNumberAndPhoneVerifiedAtIsNotNull(ticket.getPhoneNumber())) {
            throw PhoneErrors.phoneNumberTaken();
        }

        User user = User.signUp(
                request.email(), passwordEncoder.encode(request.password()), request.nickname());
        user.verifyPhone(ticket.getPhoneNumber(), now);
        try {
            // 위 검사들과 INSERT 사이에 다른 요청이 같은 값을 넣을 수 있다. 유니크 제약이
            // 최종 판정자이므로 위반을 409로 되돌린다 — 500으로 나가면 계약이 아니다.
            // 어느 제약이 깨졌는지는 예외에서 읽는다. 플러시가 실패한 영속성 컨텍스트로
            // 다시 조회하면 동작이 규정되지 않았고(JPA 3.2 §3.2.4), 그 조회마저 터지면
            // 계약상 409여야 하는 응답이 500으로 나간다.
            userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            throw signupConflict(e);
        }
        ticket.consume(now);
        return MyProfileResponse.ofNewUser(user);
    }

    /**
     * 그 목적으로 쓸 수 있는 인증 건인가.
     *
     * <p>목적이 다른 건은 <b>404</b>다. 403이 아닌 것은 소유자 개념이 없기 때문이고, 409가
     * 아닌 것은 그 화면에서 도달할 수 없는 id이기 때문이다 — 그 회원에게 그런 티켓은 없다.
     *
     * <p>가입과 재설정이 같은 판정을 쓴다. 목적만 인자로 받는다 — 규칙을 두 벌 두면 갈라진다.
     *
     * <p><b>코드를 가장 먼저 대조한다.</b> id는 순차 BIGINT라 남의 익은 티켓을 훑어 찾을 수
     * 있고, 그걸로 가입하면 피해자의 번호가 공격자 계정에 인증된 채 박힌다 — 피해자는 그
     * 번호로 영영 가입하지 못한다. 발급 응답을 받은 사람만 아는 값은 코드뿐이므로 코드가
     * 티켓의 소유 증표다. 불일치는 403이며 티켓 상태를 아무것도 흘리지 않는다.
     */
    private PhoneVerification requireVerifiedTicket(
            Long verificationId, String code, VerificationPurpose purpose, Instant now) {
        // 배타 잠금으로 읽는다 — 같은 id로 동시에 들어온 두 가입이 모두 소진 전 상태를
        // 보면 같은 번호가 두 계정에 인증된 채로 남는다(PhoneVerificationRepository 참고).
        PhoneVerification ticket = verificationRepository.findByIdForUpdate(verificationId)
                .orElseThrow(PhoneErrors::verificationNotFound);
        if (!ticket.getCode().equals(code)) {
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
        if (ticket.getPurpose() != purpose) {
            throw PhoneErrors.verificationNotFound();
        }
        if (ticket.isConsumed()) {
            throw PhoneErrors.codeDiscarded();
        }
        if (!ticket.isVerified()) {
            throw PhoneErrors.notVerified();
        }
        if (!ticket.getVerifiedAt().plus(TICKET_TTL).isAfter(now)) {
            throw PhoneErrors.codeExpired();
        }
        return ticket;
    }

    /**
     * 비밀번호 재설정. 번호 소유 증명만으로 바꾸고 그 회원의 세션을 전부 폐기한다
     * ({@code ACC-AUTH-008}).
     *
     * <p>토큰을 발급하지 않는다 — 클라이언트는 새 비밀번호로 로그인한다. {@link #signUp}과
     * 같은 이유로 토큰 발급 경로를 하나로 유지한다.
     *
     * <p><b>트랜잭션이 둘인 것은 의도다.</b> 코드 불일치의 확인 상한 증가가 403과 함께
     * 롤백되면 추측이 공짜가 되어 상한이 성립하지 않는다 — 증가를 먼저 커밋하고 그다음에
     * 던진다. {@link PhoneVerificationService#check}가 제공자 호출을 사이에 두고 쓰는 것과
     * 같은 이유이고 같은 모양이다. 그래서 이 메서드에는 {@code @Transactional}이 없다.
     */
    public void resetPassword(PasswordResetRequest request) {
        if (Boolean.FALSE.equals(transactionTemplate.execute(
                status -> burnCheckUnlessCodeMatches(
                        request.phoneVerificationId(), request.code(),
                        VerificationPurpose.PASSWORD_RESET)))) {
            // 남의 티켓 id를 내민 것이다. 위 트랜잭션이 커밋한 증가는 그대로 남는다.
            throw ApiException.of(ErrorCode.FORBIDDEN);
        }
        String email = transactionTemplate.execute(status -> applyPasswordReset(request));
        loginAttempts.forget(email);
    }

    /**
     * 소유 증표 대조 한 번. 맞으면 {@code true}, 틀리면 확인 상한을 한 칸 태우고
     * {@code false}다 — 여기서 던지면 롤백이 그 증가를 지운다. 403은 호출자가 낸다.
     *
     * <p>순서가 계약이다. <b>목적</b>이 먼저다 — 다른 목적의 티켓은 이 경로에서 없는 id와
     * 구분되지 않아야 한다. <b>상한</b>이 코드 대조보다 앞이다 — 뒤에 두면 상한에 걸린
     * 티켓이 "맞았다/틀렸다"를 여전히 흘린다({@link PhoneVerificationService#check}와 같다).
     *
     * <p>확인 경로와 같은 카운터를 쓰므로 티켓 하나당 시도는 두 경로를 합쳐
     * {@link PhoneVerificationService#MAX_CHECKS}회다. 가입도 재설정도 permitAll이라,
     * 목적을 먼저 걸러내지 않으면 남의 목적 티켓의 상한을 대신 태워 줄 수 있다.
     *
     * <p><b>{@link #requireVerifiedTicket}과 순서가 반대인 것은 의도다.</b> 저쪽은 코드가
     * 먼저고 목적이 나중이라 목적이 다른 티켓도 "코드가 틀렸다"는 403으로 덮인다. 여기서
     * 그렇게 하면 아무 id에 아무 코드나 넣었을 때 <b>확인 상한을 태우지 않고</b> 그 id가
     * 존재하는지를 알아내는 오라클이 생긴다 — 순차 BIGINT라 전수 조사가 공짜가 된다.
     * 그래서 목적을 먼저 본다. 대가로 이 경로는 "살아 있는 {@code PASSWORD_RESET} 티켓이면
     * 403, 아니면 404"를 흘린다 — 어떤 순차 id가 재설정 티켓인지가 드러난다. 그 정보는
     * 한 칸씩 태워 가며 사야 하고 티켓당 {@link PhoneVerificationService#MAX_CHECKS}회에
     * 묶이는 반면, 반대로 두면 무료 오라클이 된다. 둘 중 싼 쪽을 골랐다.
     */
    private boolean burnCheckUnlessCodeMatches(
            Long verificationId, String code, VerificationPurpose purpose) {
        // 배타 잠금 — 확인 경로와 같은 카운터라 같은 이유로 잠근다(PhoneVerificationService.beginCheck).
        PhoneVerification ticket = verificationRepository.findByIdForUpdate(verificationId)
                .orElseThrow(PhoneErrors::verificationNotFound);
        if (ticket.getPurpose() != purpose) {
            throw PhoneErrors.verificationNotFound();
        }
        if (ticket.getCheckCount() >= PhoneVerificationService.MAX_CHECKS) {
            throw PhoneErrors.tooManyChecks();
        }
        if (!ticket.getCode().equals(code)) {
            ticket.recordCheck();
            return false;
        }
        return true;
    }

    /** 두 번째 트랜잭션. 코드는 이미 맞았고, 여기서 티켓의 나머지 상태와 계정을 본다. */
    private String applyPasswordReset(PasswordResetRequest request) {
        Instant now = Kst.now();
        PhoneVerification ticket = requireVerifiedTicket(
                request.phoneVerificationId(), request.code(),
                VerificationPurpose.PASSWORD_RESET, now);
        User user = userRepository
                .findByPhoneNumberAndPhoneVerifiedAtIsNotNull(ticket.getPhoneNumber())
                .orElseThrow(AuthErrors::accountNotFound);

        user.changePassword(passwordEncoder.encode(request.newPassword()), now);
        ticket.consume(now);
        // 옛 비밀번호로 시작한 번호 교체도 버린다. 번호는 비밀번호를 되찾는 유일한 수단이라 재설정 뒤에 넘어가면
        // 주인이 다시 재설정할 수도 없다.
        verificationRepository.discardPendingChanges(user.getId(), now);
        // 세션과 같은 이유로 기기 구독도 지운다. 구독은 세션 없이도 알림을 보내므로 남기면 계정을
        // 빼앗았던 브라우저에 채팅·주문 알림이 계속 뜬다. 회원의 기기는 다음 로그인 때 화면이 다시 등록한다.
        pushDevices.forgetAll(user.getId());
        // 폐기가 마지막이다. revokeAllLive가 영속성 컨텍스트를 비우므로(clearAutomatically)
        // 뒤에 오는 엔터티 변경은 detach된 인스턴스에 찍혀 조용히 사라진다. 앞의 두 변경은
        // 이 호출의 flushAutomatically가 먼저 내보낸다.
        sessionRepository.revokeAllLive(user.getId(), now);
        return user.getEmail();
    }

    /**
     * 로그인. 액세스 토큰과 리프레시 토큰을 각각 1개 발급하고 세션 1건을 커밋한다.
     *
     * <p>같은 자격증명으로 두 번 로그인하면 세션 두 건이 각자의 만료까지 함께 유효하다 —
     * 다중 기기 로그인은 허용이며 세션 목록 조회 경로는 만들지 않는다({@code ACC-AUTH-006}).
     *
     * <p>비밀번호를 대조하기 전에 시도 횟수를 센다({@code ACC-AUTH-009}). 가입된 계정은 요청에 적힌 글자가
     * 아니라 <b>저장된 이메일</b>로 센다 — MySQL은 대소문자와 악센트를 구분하지 않아서, 적힌 대로 세면 표기만
     * 바꿔 같은 계정을 계속 시도할 수 있다.
     *
     * @param address 요청을 보낸 주소
     */
    @Transactional
    public TokenResponse login(LoginRequest request, String address) {
        Optional<User> found = userRepository.findByEmail(request.email());
        String email = found.map(User::getEmail).orElse(request.email());
        Instant now = Kst.now();
        loginAttempts.acquire(address, email, now);
        if (found.isEmpty()) {
            passwordEncoder.matches(request.password(), dummyHash);
            throw AuthErrors.authenticationFailed();
        }
        User user = found.get();
        if (!passwordEncoder.matches(request.password(), user.passwordHash())) {
            throw AuthErrors.authenticationFailed();
        }
        // 대조하는 사이 비밀번호가 재설정됐으면 여기서 멈춘다. 그대로 두면 재설정이 세션을 모두 폐기한 뒤에
        // 옛 비밀번호로 만든 세션이 하나 남는다(ACC-AUTH-008).
        if (!userRepository.currentPasswordHash(user.getId()).filter(user.passwordHash()::equals).isPresent()) {
            throw AuthErrors.authenticationFailed();
        }
        loginAttempts.succeeded(address, email, now);
        return issue(user.getId(), user.getRole());
    }

    /**
     * 갱신(회전). 제출된 세션을 폐기하고 <b>같은 트랜잭션에서</b> 새 세션을 만든다
     * ({@code ACC-AUTH-006}).
     *
     * <p>없는 토큰은 404, 만료·이미 폐기(재사용)는 409이며 어느 쪽도 새 토큰을 발급하지 않는다.
     * 재사용을 탐지해 그 사용자의 다른 세션까지 연쇄 폐기하지는 않는다 — 범위 밖이다.
     */
    @Transactional
    public TokenResponse refresh(RefreshTokenRequest request) {
        UserSession session = sessionRepository.findByRefreshTokenHash(hash(request.refreshToken()))
                .orElseThrow(AuthErrors::refreshTokenNotFound);
        if (session.isRevoked()) {
            throw AuthErrors.refreshTokenRevoked();
        }
        Instant now = Kst.now();
        if (session.isExpired(now)) {
            throw AuthErrors.refreshTokenExpired();
        }
        // 세션은 남았지만 회원이 없는 상태(수동 삭제 등)를 500으로 흘리지 않는다.
        User user = userRepository.findById(session.getUserId())
                .orElseThrow(AuthErrors::refreshTokenNotFound);

        // 폐기에 성공한 요청만 새 토큰을 받는다. 같은 토큰으로 동시에 들어온 두 요청 중
        // 하나는 여기서 0을 받고 409로 돌아간다 — 위의 isRevoked() 검사만으로는 그 창이 열린다.
        if (sessionRepository.revokeIfLive(session.getId(), now) == 0) {
            throw AuthErrors.refreshTokenRevoked();
        }
        return issue(user.getId(), user.getRole());
    }

    /**
     * 로그아웃. 폐기할 세션이 없거나 이미 폐기·만료됐어도 200이고 상태 변경이 없다
     * ({@code ACC-AUTH-007} 자연 멱등).
     *
     * <p>이미 발급된 액세스 토큰은 무효화되지 않는다 — 자기 만료까지 그대로 유효하다
     * ({@code ACC-AUTH-005}). 그 토큰을 즉시 끊는 경로는 설계상 존재하지 않는다.
     */
    @Transactional
    public LogoutResponse logout(RefreshTokenRequest request) {
        // 같은 조건부 UPDATE를 쓴다. 이미 폐기된 세션이면 갱신 행이 0이고 그대로 200이다.
        sessionRepository.findByRefreshTokenHash(hash(request.refreshToken()))
                .ifPresent(session -> sessionRepository.revokeIfLive(session.getId(), Kst.now()));
        return LogoutResponse.done();
    }

    /** 토큰 두 개를 발급하고 세션 1건을 남긴다. 로그인과 갱신이 같은 경로를 쓴다. */
    private TokenResponse issue(Long userId, Role role) {
        String accessToken = tokenService.issueAccessToken(userId, role);
        String refreshToken = tokenService.issueRefreshToken(userId, role);
        // 만료는 토큰 안의 exp와 같은 값이어야 한다. 발급 호출이 자기 시각을 쓰므로 여기서
        // 다시 읽은 now와 밀리초 미만의 차이가 날 수 있고, 그 차이는 계약에 영향을 주지 않는다.
        Instant now = Kst.now();
        Instant refreshExpiresAt = now.plus(jwtProperties.refreshTokenTtl());

        sessionRepository.save(UserSession.issue(userId, hash(refreshToken), refreshExpiresAt));

        return new TokenResponse(
                accessToken,
                TokenResponse.BEARER,
                Kst.at(now.plus(jwtProperties.accessTokenTtl())),
                refreshToken,
                Kst.at(refreshExpiresAt),
                userId,
                role);
    }

    /**
     * 깨진 제약에 맞는 409. 닉네임도 번호도 아니면 이메일 쪽으로 본다.
     *
     * <p>제약 이름으로 판정한다. 유니크 제약이 이메일·닉네임·인증된 번호 셋뿐이라 이 판정으로
     * 충분하고, 이름이 바뀌면 중복 가입 테스트가 먼저 깨진다.
     */
    private static ApiException signupConflict(DataIntegrityViolationException e) {
        String message = String.valueOf(e.getMostSpecificCause().getMessage());
        if (message.contains("ux_user_nickname")) {
            return AuthErrors.nicknameDuplicate();
        }
        if (message.contains("ux_user_phone_verified")) {
            return PhoneErrors.phoneNumberTaken();
        }
        return AuthErrors.emailDuplicate();
    }

    /**
     * 리프레시 토큰의 저장·조회용 해시.
     *
     * <p>BCrypt를 쓰지 않는다 — 솔트가 매번 달라 {@code ux_user_session_token}으로 조회할 수
     * 없다. 토큰은 서버가 만든 고엔트로피 값이라 사전 공격 대상이 아니므로 고정 SHA-256으로
     * 충분하다. 원문은 어디에도 저장하지 않는다({@code ACC-AUTH-006}).
     */
    private static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", e);
        }
    }
}
