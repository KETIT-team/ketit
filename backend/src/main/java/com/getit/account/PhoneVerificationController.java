package com.getit.account;

import com.getit.account.dto.PhoneCheckRequest;
import com.getit.account.dto.PhoneCheckResponse;
import com.getit.account.dto.PhoneVerificationRequest;
import com.getit.account.dto.PhoneVerificationResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 휴대전화 인증. 계약의 정본은 docs/api/account-api.md §3다.
 *
 * <p><b>두 경로 모두 토큰을 요구하지 않는다.</b> 가입과 비밀번호 찾기는 로그인 전에 부르는
 * 경로이기 때문이다. {@code purpose = CHANGE}일 때만 서비스가 토큰을 요구한다.
 *
 * <p>발급 응답에 코드가 들어 있다. MO 방식에서 코드는 사용자가 문자로 보내야 하는 값이라
 * 화면에 표시해야 하며, 제공자에 대해서는 비밀이 아니다. 다만 <b>우리 서버에 대해서는
 * 티켓의 소유 증표</b>다 — 확인과 가입 모두 그 값을 제출해야 한다.
 */
@RestController
@RequestMapping("/api/phone-verifications")
@Tag(name = "휴대전화 인증", description = "인증 코드 발급과 소유 확인")
public class PhoneVerificationController {

    private final PhoneVerificationService phoneVerificationService;

    public PhoneVerificationController(PhoneVerificationService phoneVerificationService) {
        this.phoneVerificationService = phoneVerificationService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "인증 발급",
            description = "사용자가 문자로 보낼 코드를 발급합니다. 같은 번호·같은 목적의 이전 코드는 밀려납니다.")
    public PhoneVerificationResponse request(
            @Valid @RequestBody PhoneVerificationRequest request, HttpServletRequest http) {
        return phoneVerificationService.request(request, http.getRemoteAddr());
    }

    @PostMapping("/{phoneVerificationId}/check")
    @Operation(summary = "인증 확인",
            description = "사용자가 문자를 보낸 뒤 누릅니다. 발급받은 코드를 함께 제출해야 하며, "
                    + "아직 도착하지 않았으면 verified=false로 200입니다.")
    public PhoneCheckResponse check(
            @PathVariable Long phoneVerificationId,
            @Valid @RequestBody PhoneCheckRequest request) {
        return phoneVerificationService.check(phoneVerificationId, request.code());
    }
}
