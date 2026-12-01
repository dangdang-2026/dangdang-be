package com.dangdang.domain.auth.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

// 비밀번호 재설정 링크 확인 (#202). 쓸 수 없는 링크는 에러로 가서 valid는 항상 true
public record PasswordResetVerifyResponse(
        @Schema(description = "쓸 수 있는 링크인지 (쓸 수 없으면 400 에러라 항상 true)", example = "true") boolean valid,
        @Schema(description = "화면에 보일 가린 이메일", example = "ji***@x.com") String email,
        @Schema(description = "링크가 끝나는 때 (보낸 뒤 30분)", example = "2026-11-30T05:30:00Z") Instant expiresAt) {

    public static PasswordResetVerifyResponse of(String email, Instant expiresAt) {
        return new PasswordResetVerifyResponse(true, KakaoLoginResponse.mask(email), expiresAt);
    }
}
