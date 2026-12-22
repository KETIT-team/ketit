package com.getit.account.dto;

import com.getit.account.VerificationPurpose;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 인증 발급 요청. 검증 규칙의 정본은 docs/api/account-api.md §3이다.
 *
 * <p><b>번호 형식이 예전보다 좁다.</b> OCTOMO가 {@code 010}으로 시작하는 11자리 숫자만
 * 받으므로 그 형식만 통과시킨다 — 여기서 걸러 두면 제공자가 400을 돌려주는 상황이 생기지 않는다.
 *
 * @param channel {@code null}이면 {@link IssueChannel#MOBILE}로 본다. QR은 {@code PC}에만 발급한다
 * @param currentPassword {@code CHANGE}에만 필수다({@code ACC-PHONE-006}). 다른 목적은 보지 않는다
 */
public record PhoneVerificationRequest(
        @NotBlank(message = "휴대전화번호를 입력해 주세요.")
        @Pattern(regexp = "010\\d{8}",
                message = "휴대전화번호는 010으로 시작하는 숫자 11자리입니다.")
        String phoneNumber,
        @NotNull(message = "인증 목적을 선택해 주세요.") VerificationPurpose purpose,
        IssueChannel channel,
        String currentPassword) {

    public IssueChannel channelOrDefault() {
        return channel == null ? IssueChannel.MOBILE : channel;
    }
}
