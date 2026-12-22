package com.getit.account.dto;

import com.getit.common.validation.MaxUtf8Bytes;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 비밀번호 재설정 요청. 검증 규칙의 정본은 docs/api/account-api.md §2다.
 *
 * <p><b>이메일을 받지 않는다.</b> 인증된 번호는 계정 하나에만 속하므로({@code ACC-PHONE-003})
 * 번호만으로 회원이 유일하게 정해지고, 이메일까지 잊은 회원도 들어올 수 있다.
 *
 * <p><b>비밀번호 확인 값을 받지 않는다.</b> 두 번 입력받는 것은 오타를 막는 화면의 장치이지
 * 서버가 판정할 계약이 아니다 — 서버로 보내면 같은 규칙이 두 곳에 생겨 갈라진다.
 *
 * @param code 발급 응답으로 받은 본문 전체(접두사 포함). 이 값이 티켓의 소유 증표다
 */
public record PasswordResetRequest(
        @NotNull(message = "휴대전화 인증을 먼저 완료해 주세요.") Long phoneVerificationId,
        @NotBlank(message = "인증 문자로 받은 코드를 입력해 주세요.") String code,
        @NotBlank(message = "새 비밀번호를 입력해 주세요.")
        @Size(min = 8, max = 72, message = "비밀번호는 8자 이상 72자 이하로 입력해 주세요.")
        @MaxUtf8Bytes(value = 72, message = "비밀번호가 너무 깁니다. 한글은 24자까지 쓸 수 있습니다.")
        String newPassword) {
}
