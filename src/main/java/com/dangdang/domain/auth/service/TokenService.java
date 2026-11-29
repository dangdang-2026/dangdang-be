package com.dangdang.domain.auth.service;

import com.dangdang.domain.auth.dto.response.TokenResponse;
import com.dangdang.domain.auth.exception.AuthErrorCode;
import com.dangdang.domain.auth.infra.RefreshTokenStore;
import com.dangdang.domain.push.service.PushSubscriptionService;
import com.dangdang.domain.user.entity.User;
import com.dangdang.domain.user.repository.UserRepository;
import com.dangdang.global.config.property.JwtProperties;
import com.dangdang.global.exception.CustomException;
import com.dangdang.global.security.AuthPrincipal;
import com.dangdang.global.security.jwt.JwtProvider;
import com.dangdang.global.security.jwt.TokenType;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class TokenService {

    private final JwtProvider jwtProvider;
    private final JwtProperties jwtProperties;
    private final RefreshTokenStore refreshTokenStore;
    private final UserRepository userRepository;
    private final PushSubscriptionService pushSubscriptionService;   // 푸시 구독은 로그인 세션(jti)에 묶임 (#173)

    // Access + Refresh 를 만들고, Refresh 는 Redis 에 적어 둔다
    public TokenResponse issue(AuthPrincipal principal) {
        return issueSession(principal).tokens();
    }

    private record Issued(TokenResponse tokens, String jti) {
    }

    private Issued issueSession(AuthPrincipal principal) {
        String jti = UUID.randomUUID().toString();
        String accessToken = jwtProvider.createAccessToken(principal);
        String refreshToken = jwtProvider.createRefreshToken(principal.userId(), jti);
        refreshTokenStore.save(
                jti, principal.userId(), Duration.ofSeconds(jwtProperties.refreshTokenValidityInSeconds()));
        return new Issued(new TokenResponse(accessToken, refreshToken), jti);
    }

    // 재발급: 쓴 Refresh 는 지우고 새로 한 쌍 (한 번 쓰면 끝 = 훔친 토큰을 오래 못 씀)
    // 옛 세션에 묶인 푸시 구독은 새 세션으로 옮김 (#173). 구독을 옮기다 실패해도 재발급은 막지 않음
    // 옮기기는 자기 트랜잭션으로 따로 커밋해서(REQUIRES_NEW) 여기 트랜잭션은 읽기 전용 그대로
    @Transactional(readOnly = true)
    public TokenResponse reissue(String refreshToken) {
        Claims claims = parseRefresh(refreshToken);
        if (!refreshTokenStore.delete(claims.getId())) {
            log.warn("[Auth] 이미 쓴(또는 로그아웃한) Refresh - 사용자: {}", claims.getSubject());
            throw new CustomException(AuthErrorCode.INVALID_TOKEN);
        }
        User user = userRepository.findById(Long.valueOf(claims.getSubject()))
                .orElseThrow(() -> new CustomException(AuthErrorCode.INVALID_TOKEN)); // 탈퇴한 회원
        log.info("[Auth] 토큰 재발급 - 사용자: {}", user.getId());
        Issued issued = issueSession(AuthPrincipal.from(user));
        try {
            pushSubscriptionService.moveSession(claims.getId(), issued.jti());
        } catch (RuntimeException e) {   // 이 기기 푸시는 다음 구독 때 다시 묶임
            log.warn("[Auth] 재발급 때 푸시 구독 옮기기 실패 - 사용자: {}: {}", user.getId(), e.getClass().getSimpleName());
        }
        return issued.tokens();
    }

    // 로그아웃: Redis 에서 지우고, 이 세션에 묶인 푸시 구독도 끊음 (#173 — 이 기기로 이 계정 알림이 더 안 가게)
    // 이상한 토큰이어도 에러 없이 끝낸다 (쿠키는 어차피 지움). 만료된 토큰이면 세션이 이미 끝나서 보낼 때 걸러짐
    public void revoke(String refreshToken) {
        try {
            Claims claims = jwtProvider.parse(refreshToken, TokenType.REFRESH_TOKEN);
            refreshTokenStore.delete(claims.getId());
            int revoked = pushSubscriptionService.revokeSession(claims.getId());
            log.info("[Auth] 로그아웃 - 사용자: {}, 끊은 푸시 구독: {}", claims.getSubject(), revoked);
        } catch (JwtException | IllegalArgumentException e) {
            log.info("[Auth] 로그아웃 - 토큰 없음 또는 만료");
        }
    }

    // 지금 로그인 세션의 번호 (refresh 토큰 jti). 토큰이 없거나 틀렸거나 이미 끝난 세션이면 null (#173 푸시 구독 묶기)
    public String liveSessionId(String refreshToken) {
        if (refreshToken == null) {
            return null;
        }
        try {
            String jti = jwtProvider.parse(refreshToken, TokenType.REFRESH_TOKEN).getId();
            return refreshTokenStore.exists(jti) ? jti : null;
        } catch (JwtException | IllegalArgumentException e) {
            return null;
        }
    }

    private Claims parseRefresh(String refreshToken) {
        if (refreshToken == null) {
            throw new CustomException(AuthErrorCode.INVALID_TOKEN);
        }
        try {
            return jwtProvider.parse(refreshToken, TokenType.REFRESH_TOKEN);
        } catch (JwtException | IllegalArgumentException e) {
            throw new CustomException(AuthErrorCode.INVALID_TOKEN);
        }
    }
}
