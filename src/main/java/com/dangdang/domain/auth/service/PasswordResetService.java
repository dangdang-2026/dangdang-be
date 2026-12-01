package com.dangdang.domain.auth.service;

import com.dangdang.domain.auth.dto.response.AuthRetryInfo;
import com.dangdang.domain.auth.dto.response.PasswordResetVerifyResponse;
import com.dangdang.domain.auth.exception.AuthErrorCode;
import com.dangdang.domain.auth.infra.EmailSender;
import com.dangdang.domain.auth.infra.LoginAttemptStore;
import com.dangdang.domain.auth.infra.PasswordResetStore;
import com.dangdang.domain.auth.infra.RefreshTokenStore;
import com.dangdang.domain.user.entity.User;
import com.dangdang.domain.user.enums.AuthProvider;
import com.dangdang.domain.user.repository.UserRepository;
import com.dangdang.global.config.property.FrontProperties;
import com.dangdang.global.exception.CustomException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.Base64;

@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetService {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final PasswordResetStore resetStore;
    private final RefreshTokenStore refreshTokenStore;
    private final LoginAttemptStore loginAttemptStore;
    private final EmailSender emailSender;
    private final PasswordEncoder passwordEncoder;
    private final FrontProperties frontProperties;

    // 1) 링크 보내기. 가입 여부와 관계없이 똑같이 끝낸다 (R-04: 계정이 있는지 알려 주지 않음)
    @Transactional(readOnly = true)
    public void sendLink(String rawEmail) {
        String email = User.normalize(rawEmail);
        long wait = resetStore.startResendWait(email);   // 없는 이메일도 똑같이 기다림 (R-04)
        if (wait > 0) {
            throw new CustomException(AuthErrorCode.RESEND_TOO_SOON, AuthErrorCode.RESEND_TOO_SOON.getMessage(),
                    AuthRetryInfo.waitSeconds(wait));
        }
        if (resetStore.increaseSendCount(email) > PasswordResetStore.MAX_SENDS_PER_DAY) {
            resetStore.clearResendWait(email);   // 오늘은 끝 → 「다시 받기」 타이머가 뜨지 않게
            throw new CustomException(AuthErrorCode.RESET_SEND_LIMIT); // 없는 이메일도 똑같이 셈
        }
        User user = userRepository.findByEmail(email).orElse(null);
        if (user == null || user.getAuthProvider() != AuthProvider.EMAIL) {
            log.info("[Auth] 재설정 요청 - 보낼 계정 없음: {}", email); // 카카오 계정은 비밀번호가 없음
            return;
        }
        String token = newToken();
        resetStore.save(user.getId(), token);
        // 메일은 따로(@Async) 보내고 실패해도 응답은 같다 (계정이 있는지 드러나지 않게) → 실패해도 오늘 횟수는 셈
        emailSender.sendPasswordResetLink(email, frontProperties.baseUrl() + "/reset-password?token=" + token);
        log.info("[Auth] 재설정 링크 발송 - 사용자: {}", user.getId());
    }

    // 링크를 열었을 때 쓸 수 있는지 미리 확인 (#202). 링크를 쓰지 않아서 confirm 때 그대로 쓸 수 있다
    @Transactional(readOnly = true)
    public PasswordResetVerifyResponse verify(String token) {
        PasswordResetStore.LinkStatus status = resetStore.status(token);
        if (status.state() == PasswordResetStore.LinkState.USED) {
            throw new CustomException(AuthErrorCode.RESET_LINK_USED);
        }
        if (status.state() != PasswordResetStore.LinkState.VALID) {
            throw new CustomException(AuthErrorCode.RESET_LINK_EXPIRED);
        }
        User user = userRepository.findById(status.userId())
                .orElseThrow(() -> new CustomException(AuthErrorCode.RESET_LINK_EXPIRED)); // 그 사이 탈퇴
        return PasswordResetVerifyResponse.of(user.getEmail(), status.expiresAt());
    }

    // 2) 새 비밀번호 저장. 성공하면 링크 끝 + 모든 기기 로그아웃
    @Transactional
    public void confirm(String token, String newPassword) {
        Long userId = resetStore.findUserId(token);
        if (userId == null) {
            throw new CustomException(AuthErrorCode.RESET_LINK_EXPIRED); // R-09
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new CustomException(AuthErrorCode.RESET_LINK_EXPIRED)); // 그 사이 탈퇴
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new CustomException(AuthErrorCode.SAME_AS_OLD_PASSWORD); // R-07. 링크는 그대로 -> 다시 입력 가능
        }
        if (!resetStore.consume(token, userId)) {
            throw new CustomException(AuthErrorCode.RESET_LINK_EXPIRED); // 동시에 두 번 -> 하나만
        }
        user.changePassword(passwordEncoder.encode(newPassword));
        refreshTokenStore.deleteAll(userId);
        loginAttemptStore.unlock(user.getEmail());
        log.info("[Auth] 비밀번호 재설정 - 사용자: {}", userId);
    }

    // 32바이트 무작위 -> 주소에 넣어도 안전한 글자 (43자)
    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
