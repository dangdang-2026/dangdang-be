package com.dangdang.domain.push.service;

import com.dangdang.domain.auth.infra.RefreshTokenStore;
import com.dangdang.domain.push.dto.request.PushSubscriptionRequest;
import com.dangdang.domain.push.dto.response.PushSubscriptionResponse;
import com.dangdang.domain.push.entity.PushSubscription;
import com.dangdang.domain.push.exception.PushErrorCode;
import com.dangdang.domain.push.repository.PushSubscriptionRepository;
import com.dangdang.domain.user.entity.User;
import com.dangdang.domain.user.exception.UserErrorCode;
import com.dangdang.domain.user.repository.UserRepository;
import com.dangdang.global.exception.CustomException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;

@Service
@RequiredArgsConstructor
public class PushSubscriptionService {

    private final PushSubscriptionRepository pushSubscriptionRepository;
    private final UserRepository userRepository;
    private final RefreshTokenStore refreshTokenStore;
    private final Clock clock;

    // 같은 endpoint가 또 오면 새 줄 대신 그 줄을 다시 쓴다 (endpoint UNIQUE)
    // refreshJti = 지금 로그인 세션 (요청의 refresh 쿠키, 없으면 null). 구독을 이 세션에 묶음 (#173)
    @Transactional
    public PushSubscriptionResponse subscribe(Long userId, PushSubscriptionRequest req, String refreshJti) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new CustomException(UserErrorCode.USER_NOT_FOUND));
        PushSubscription subscription = pushSubscriptionRepository.findByEndpoint(req.endpoint())
                .orElse(null);
        if (subscription == null) {
            subscription = pushSubscriptionRepository.save(PushSubscription.of(user, req.endpoint(),
                    req.keys().p256dh(), req.keys().auth(), req.userAgent(), refreshJti, clock.instant()));
        } else {
            subscription.renew(user, req.keys().p256dh(), req.keys().auth(), req.userAgent(), refreshJti);
        }
        return new PushSubscriptionResponse(subscription.getId());
    }

    // 토큰 재발급: 옛 세션의 구독을 새 세션으로 옮김 (#173)
    // 따로 커밋함(REQUIRES_NEW): 같은 트랜잭션이면 여기서 난 예외를 부르는 쪽이 잡아도 rollback-only가 남아 재발급 커밋이 실패함
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void moveSession(String oldJti, String newJti) {
        pushSubscriptionRepository.moveSession(oldJti, newJti);
    }

    // 로그아웃: 그 세션의 구독을 끊음 → 이 기기로 이 계정 알림이 더 안 감 (#173)
    @Transactional
    public int revokeSession(String jti) {
        return pushSubscriptionRepository.revokeSession(jti, clock.instant());
    }

    // 사용자가 끊을 때 — 내 것이 아니면 있어도 404
    @Transactional
    public void unsubscribe(Long userId, Long subscriptionId) {
        PushSubscription subscription = pushSubscriptionRepository.findByIdAndUserId(subscriptionId, userId)
                .orElseThrow(() -> new CustomException(PushErrorCode.SUBSCRIPTION_NOT_FOUND));
        subscription.revoke(clock.instant());
    }

    //PushReady - 알림을 받을 수 있는 구독이 하나라도 있나 (보낼 때와 같은 기준, #173)
    @Transactional(readOnly=true)
    public boolean hasActive(Long userId){
        return !deliverable(userId).isEmpty();
    }

    // 지금 보낼 수 있는 구독: 끊지 않았고, 묶인 로그인 세션이 살아 있음 (#173)
    // 로그인이 만료되거나 로그아웃된 기기(세션이 Redis에 없음)는 뺌. 세션 칸이 비어 있는 예전 구독은 넣음
    @Transactional(readOnly=true)
    public List<PushSubscription> deliverable(Long userId) {
        return pushSubscriptionRepository.findAllByUserIdAndRevokedAtIsNull(userId).stream()
                .filter(s -> s.getRefreshJti() == null || refreshTokenStore.exists(s.getRefreshJti()))
                .toList();
    }

    // 푸시 서버가 "죽은 구독"이라고 할 때 (404,410)
    @Transactional
    public void revokeGone(Long subscriptionId) {
        pushSubscriptionRepository.findById(subscriptionId)
                .ifPresent(subscription -> subscription.revoke(clock.instant()));
    }
}
