-- 푸시 구독을 로그인 세션(refresh 토큰 jti)에 묶는다 (#173)
-- 로그아웃하면 그 세션의 구독을 끊고, 로그인이 만료된(Redis에 jti가 없는) 기기에는 보내지 않는다
-- 재발급 때 새 jti로 옮긴다. null = 이 칸이 생기기 전 구독 (지금처럼 보내고, 다시 구독하면 묶임)
ALTER TABLE push_subscriptions ADD COLUMN refresh_jti VARCHAR(64);

CREATE INDEX ix_push_subscriptions_refresh_jti ON push_subscriptions (refresh_jti);   -- 재발급·로그아웃 때 세션으로 찾음
