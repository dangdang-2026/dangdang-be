-- 알림 지연 = 보낸 시각(sent_at) - 보낼 시각(scheduled_at)  (개발 계획 M6 「알림 지연」)
-- seed_due_reminders.sql 뒤 몇 분 기다렸다가 돌린다. 아직 SCHEDULED인 것도 센다
SELECT count(*)                                                        AS total,
       count(*) FILTER (WHERE status = 'SENT')                         AS sent,
       count(*) FILTER (WHERE status = 'SCHEDULED')                    AS waiting,
       round(percentile_cont(0.50) WITHIN GROUP (ORDER BY extract(epoch FROM sent_at - scheduled_at))::numeric, 1) AS p50_sec,
       round(percentile_cont(0.95) WITHIN GROUP (ORDER BY extract(epoch FROM sent_at - scheduled_at))::numeric, 1) AS p95_sec,
       round(max(extract(epoch FROM sent_at - scheduled_at))::numeric, 1)                                         AS max_sec
FROM reminders
WHERE user_id IN (SELECT id FROM users WHERE email LIKE 'load-%@load.test');
