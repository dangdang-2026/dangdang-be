package com.dangdang.domain.auth.infra;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;


//비밀번호 재설정 링크 (AUTH-06: 30분, 한 번만)
@Component
@RequiredArgsConstructor
public class PasswordResetStore {

    public static final Duration LINK_TTL = Duration.ofMinutes(30);
    public static final int MAX_SENDS_PER_DAY = 5;
    public static final Duration RESEND_WAIT = Duration.ofSeconds(60);

    private static final String TOKEN = "pwreset:token";       //해시 -> 회원번호
    private static final String USER= "pwreset:user";
    private static final String SENDS="pwreset:sends";
    private static final String WAIT = "pwreset:wait:";
    // 링크를 쓴 뒤 「이미 씀」을 알려 주려고 하루 동안 남기는 표시 (#202). 해시 -> 1
    private static final String USED = "pwreset:used:";
    static final Duration MARK_TTL = Duration.ofDays(1);

    // 링크 상태. 링크를 쓰지는 않는다 (확인만)
    public enum LinkState { VALID, USED, EXPIRED }

    public record LinkStatus(LinkState state, Long userId, Instant expiresAt) {}

    private final StringRedisTemplate redis;

    public long increaseSendCount(String email) {
        String key = sendKey(email);
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1) {
            redis.expire(key, Duration.ofDays(1));
        }
        return count == null ? 0 : count;
    }

    // 다시 받기 대기를 시작한다. 이미 대기 중이면 남은 초, 새로 시작했으면 0 (EmailVerificationStore와 같음)
    public long startResendWait(String email) {
        if (Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(WAIT + email, "1", RESEND_WAIT))) {
            return 0;
        }
        Long ttl = redis.getExpire(WAIT + email, TimeUnit.SECONDS);
        return ttl == null || ttl <= 0 ? 1 : ttl;
    }

    public void clearResendWait(String email) {
        redis.delete(WAIT + email);
    }

    //새 링크 만들면 예전 링크 파기
    public void save(Long userId, String token) {
        String old = redis.opsForValue().get(USER + userId);
        if (old != null) {
            redis.delete(TOKEN + old);
        }
        String hash = hash(token);
        redis.opsForValue().set(TOKEN + hash, String.valueOf(userId), LINK_TTL);
        redis.opsForValue().set(USER + userId, hash, LINK_TTL);
    }

    // 링크가 아직 쓸 수 있는지 (#202). 없는 토큰도 EXPIRED (confirm의 AUTH_40008과 같게)
    public LinkStatus status(String token) {
        String hash = hash(token);
        String userId = redis.opsForValue().get(TOKEN + hash);
        if (userId != null) {
            Long ttl = redis.getExpire(TOKEN + hash, TimeUnit.MILLISECONDS);
            if (ttl != null && ttl > 0) {
                return new LinkStatus(LinkState.VALID, Long.valueOf(userId), Instant.now().plusMillis(ttl));
            }
        }
        if (Boolean.TRUE.equals(redis.hasKey(USED + hash))) {
            return new LinkStatus(LinkState.USED, null, null);
        }
        return new LinkStatus(LinkState.EXPIRED, null, null);   // 30분 지남 · 새 링크를 받아 무효 · 없는 토큰
    }

    // 없으면 null
    public Long findUserId(String token){
        String userId = redis.opsForValue().get(TOKEN + hash(token));
        return userId == null ? null : Long.valueOf(userId);
    }

    // 지웠으면 true. 동시에 두 번 눌러도 한 번만 성공하게
    public boolean consume(String token, Long userId) {
        redis.delete(USER + userId);
        String hash = hash(token);
        boolean consumed = Boolean.TRUE.equals(redis.delete(TOKEN + hash));
        if (consumed) {
            redis.opsForValue().set(USED + hash, "1", MARK_TTL);   // 확인 API가 「이미 씀」을 알려 주게 (#202)
        }
        return consumed;
    }

    private static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // 자바에 항상 있어서 실제로는 안 남
        }
    }

    private static String sendKey(String email) {
        return SENDS + email + ":" + LocalDate.now(ZoneId.of("Asia/Seoul"));   // 키 모양은 지금과 같게
    }
}
