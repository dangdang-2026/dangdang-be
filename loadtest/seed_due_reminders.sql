-- ⚠️ 로컬·부하 테스트용 DB에서만. seed_users.sql 다음에.
-- 부하 회원 1000명에게 「지금부터 1분 뒤」 공복 알림을 한꺼번에 예약한다 (모두 같은 시각 = 가장 나쁜 경우)
-- 바꾸려면: generate_series 대신 LIMIT 숫자로 사람 수 조절
DELETE FROM reminders WHERE user_id IN (SELECT id FROM users WHERE email LIKE 'load-%@load.test');

INSERT INTO reminders (user_id, slot, scheduled_at, status)
SELECT id, 'FASTING', date_trunc('minute', now()) + interval '1 minute', 'SCHEDULED'
FROM users WHERE email LIKE 'load-%@load.test'
ORDER BY id
LIMIT 1000;

SELECT count(*) AS scheduled, min(scheduled_at) AS at FROM reminders
WHERE user_id IN (SELECT id FROM users WHERE email LIKE 'load-%@load.test');
