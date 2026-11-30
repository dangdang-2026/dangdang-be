-- 부하 테스트로 만든 것 지우기 (회원을 지우면 혈당·알림·구독도 같이 지워진다 — ON DELETE CASCADE)
DELETE FROM users WHERE email LIKE 'load-%@load.test';
