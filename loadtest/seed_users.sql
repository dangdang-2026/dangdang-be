-- ⚠️ 로컬·부하 테스트용 DB에서만. 운영(dang-dang.site) DB에 절대 돌리지 않는다.
-- 부하 테스트 회원 1000명: load-0001@load.test … load-1000@load.test / 비밀번호 abcd1234 (시험용)
-- password_hash = BCrypt("abcd1234") — 진짜 비밀번호가 아니라 시험용이라 파일에 둬도 된다
-- ⚠️ 밖에서 들어올 수 있는 서버(개발 서버)에 넣을 때는 H⓪에서 임의 비밀번호로 바꾸고, 끝나면 cleanup.sql로 꼭 지운다
INSERT INTO users (email, display_name, auth_provider, password_hash, role, email_verified_at)
SELECT format('load-%s@load.test', lpad(i::text, 4, '0')), format('부하%s', i), 'EMAIL',
       '$2a$10$Q17as1ZW24v00El.qgDkr.34XkHQfaloWNsrSymrMahoRPlWj7agG', 'USER', now()
FROM generate_series(1, 1000) AS i
ON CONFLICT DO NOTHING;

-- 알림 지연 시험용 기기 (가짜 주소 — PUSH_SENDER=log라 실제로 보내지 않는다)
INSERT INTO push_subscriptions (user_id, endpoint, p256dh, auth_secret)
SELECT id, 'https://load.test/push/' || id, 'key', 'secret'
FROM users WHERE email LIKE 'load-%@load.test'
ON CONFLICT DO NOTHING;

-- 건강정보(SENSITIVE) 동의 — 혈당 저장 API가 동의를 요구한다 (SensitiveConsentGuard, 없으면 USER_40302)
-- 'v1'은 ConsentType.SENSITIVE.getVersion() 현재 값. 버전이 바뀌면 여기도 맞춘다
INSERT INTO consent_events (user_id, consent_type, document_version, granted, occurred_at)
SELECT u.id, 'SENSITIVE', 'v1', true, now()
FROM users u
WHERE u.email LIKE 'load-%@load.test'
  AND NOT EXISTS (SELECT 1 FROM consent_events c WHERE c.user_id = u.id AND c.consent_type = 'SENSITIVE');

SELECT count(*) AS load_users FROM users WHERE email LIKE 'load-%@load.test';
