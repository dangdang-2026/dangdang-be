-- 혈당 등록 재시도 중복 막기 (#230)
-- 앱이 등록마다 정한 번호(client_request_id, 기기의 record.id)를 같이 보낸다.
-- 같은 번호로 다시 오면 새로 만들지 않고 이미 저장한 기록을 돌려준다 (오프라인 저장 큐 재시도 대비).
-- null = 번호 없이 보낸 등록 (지금처럼). 사용자·번호마다 살아 있는 기록 한 줄
-- (지운 기록은 빼서, 지운 뒤 같은 번호로 다시 등록하면 새로 저장된다. 챗봇 #198과 같은 패턴)
ALTER TABLE readings ADD COLUMN client_request_id VARCHAR(64);

CREATE UNIQUE INDEX uq_readings_client_request
    ON readings (user_id, client_request_id)
    WHERE client_request_id IS NOT NULL AND deleted_at IS NULL;
