-- 기준 적용 시점을 시각 단위로 (같은 날 기준을 바꾼 앞뒤로 기록을 나누기 위함, #259)
-- effective_from(한국 날짜)은 화면·호환용으로 그대로 두고, 기준 찾기는 effective_at(시각)으로 함
ALTER TABLE criteria_versions ADD COLUMN effective_at TIMESTAMPTZ;

-- 이미 있는 줄: 적용일 0시(한국)로 채움
UPDATE criteria_versions
SET effective_at = effective_from::timestamp AT TIME ZONE 'Asia/Seoul';

ALTER TABLE criteria_versions ALTER COLUMN effective_at SET NOT NULL;

-- 지금 기준 찾기도 시각 순으로 바뀌므로 인덱스 교체
DROP INDEX ix_criteria_current;
CREATE INDEX ix_criteria_current ON criteria_versions (user_id, effective_at DESC, id DESC);
