-- #228 산후 관리 모드 — 배포 전 이미 산후(POSTPARTUM) 상태인 사용자 백필
-- 예전 출산(deliver) 처리는 측정 알림 설정(measurement_enabled)을 끄지 않았다.
-- 이번 변경으로 allowsMeasurement가 POSTPARTUM도 허용하게 되면서, 설정이 켜진 채 남은 산후 사용자는
-- 배포 직후부터 측정 알림이 다시 가기 시작할 수 있다. 산후 기본값은 멈춤이므로(마이페이지에서 다시 켤 수 있음),
-- 지금 산후 상태인 사용자의 측정 알림 설정을 한 번만 꺼 둔다.
UPDATE notification_preferences np
SET measurement_enabled = false
FROM pregnancies p
WHERE p.user_id = np.user_id
  AND p.state = 'POSTPARTUM'
  AND np.measurement_enabled = true;
