package com.getit.account;

import com.getit.account.dto.LoginRequest;
import com.getit.account.dto.LogoutResponse;
import com.getit.account.dto.MyProfileResponse;
import com.getit.account.dto.PasswordResetRequest;
import com.getit.account.dto.RefreshTokenRequest;
import com.getit.account.dto.SignupRequest;
import com.getit.account.dto.TokenResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원가입·로그인·갱신·로그아웃. 계약의 정본은 docs/api/account-api.md §2다.
 *
 * <p>다섯 경로 모두 {@code Authorization} 헤더를 요구하지 않는다 — 갱신과 로그아웃은 액세스
 * 토큰이 이미 만료된 상태에서 부르는 경로이고, 세션은 리프레시 토큰 자체가 특정한다
 * (§2 refresh·logout). 재설정은 애초에 로그인하지 못하는 사람이 부른다. 허용 목록은 {@link com.getit.common.security.SecurityConfig}가 갖는다.
 *
 * <p><b>이메일 인증·소셜 로그인·세션 목록 조회는 없다.</b> 빠뜨린 것이 아니라
 * 만들지 않기로 한 것이다(account-requirements.md §1.1). 그 경로 호출은 404다.
 *
 * <p>컨트롤러는 요청 검증과 응답 변환만 한다. 오류 응답은 만들지 않는다 —
 * {@link com.getit.common.error.GlobalExceptionHandler} 한 곳이 만든다.
 */
@RestController
@RequestMapping("/api/auth")
@Tag(name = "인증", description = "회원가입·로그인·토큰 갱신·로그아웃·비밀번호 재설정")
@SecurityRequirements
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "회원가입",
            description = "이메일·비밀번호·닉네임과 소유 확인을 마친 휴대전화 인증 건으로 회원 1건을 만듭니다. 액세스 토큰은 로그인에서 발급합니다.")
    public MyProfileResponse signUp(@Valid @RequestBody SignupRequest request) {
        return authService.signUp(request);
    }

    @PostMapping("/login")
    @Operation(summary = "로그인",
            description = "액세스 토큰(24시간)과 리프레시 토큰(14일)을 발급합니다. 한 주소에서 10분 동안 같은 계정을 10번 틀리면 429입니다.")
    public TokenResponse login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        return authService.login(request, http.getRemoteAddr());
    }

    @PostMapping("/refresh")
    @Operation(summary = "토큰 갱신",
            description = "리프레시 토큰을 회전시키고 새 토큰 두 개를 발급합니다. 제출한 토큰은 즉시 폐기됩니다.")
    public TokenResponse refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return authService.refresh(request);
    }

    @PostMapping("/logout")
    @Operation(summary = "로그아웃",
            description = "리프레시 토큰의 세션을 폐기합니다. 이미 폐기·만료된 토큰이어도 200입니다.")
    public LogoutResponse logout(@Valid @RequestBody RefreshTokenRequest request) {
        return authService.logout(request);
    }

    /**
     * 본문 없는 200이다. 다른 {@code void} 핸들러들이 쓰는 204가 아니다 —
     * {@code docs/api/account-api.md}가 이 엔드포인트를 200으로 못 박았고, 프런트 클라이언트는
     * 둘 다 성공으로 받는다. 새 {@code void} 핸들러를 쓸 때 이 메서드를 베끼지 말고
     * {@code @ResponseStatus(HttpStatus.NO_CONTENT)}를 붙인 이웃을 베낀다.
     */
    @PostMapping("/password-reset")
    @Operation(summary = "비밀번호 재설정",
            description = "휴대전화 소유를 증명한 인증 건으로 비밀번호를 바꾸고 그 회원의 세션을 모두 폐기합니다. 토큰은 발급하지 않으며 새 비밀번호로 로그인합니다.")
    public void resetPassword(@Valid @RequestBody PasswordResetRequest request) {
        authService.resetPassword(request);
    }
}
