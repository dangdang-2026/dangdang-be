package com.dangdang.domain.push.repository;

import com.dangdang.domain.push.entity.PushSubscription;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, Long> {

    Optional<PushSubscription> findByEndpoint(String endpoint);

    // "내 것만" — id가 있어도 다른 사람 것이면 비어서 나온다
    Optional<PushSubscription> findByIdAndUserId(Long id, Long userId);

    // 살아 있는 구독 전부 (revoked_at IS NULL)
    List<PushSubscription> findAllByUserIdAndRevokedAtIsNull(Long userId);

    boolean existsByUserIdAndRevokedAtIsNull(Long userId);

    // 토큰 재발급: 옛 세션에 묶인 구독을 새 세션으로 옮김 (#173)
    @Modifying
    @Query("update PushSubscription s set s.refreshJti = :newJti where s.refreshJti = :oldJti")
    int moveSession(@Param("oldJti") String oldJti, @Param("newJti") String newJti);

    // 로그아웃: 그 세션에 묶인 살아 있는 구독을 끊음 (#173). 끊은 구독은 세션에서도 떼어 냄
    @Modifying
    @Query("update PushSubscription s set s.revokedAt = :now, s.refreshJti = null "
            + "where s.refreshJti = :jti and s.revokedAt is null")
    int revokeSession(@Param("jti") String jti, @Param("now") Instant now);
}
