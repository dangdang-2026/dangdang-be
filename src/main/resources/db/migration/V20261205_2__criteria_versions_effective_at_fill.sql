-- 배포 중 호환용 임시 트리거 (#259)
-- 블루그린 전환 동안 옛 서버는 effective_at 없이 INSERT함 → NOT NULL 위반으로 기준 저장·빈 기준 생성이 실패하지 않게
-- effective_at이 비어서 들어온 줄만 적용일 0시(한국)로 채움. 새 서버가 보낸 값(분 단위 시각)은 그대로 둠
-- 옛 서버가 모두 내려간 뒤 다음 배포에서 지워도 됨
CREATE OR REPLACE FUNCTION criteria_versions_fill_effective_at() RETURNS trigger AS $$
BEGIN
    IF NEW.effective_at IS NULL THEN
        NEW.effective_at := NEW.effective_from::timestamp AT TIME ZONE 'Asia/Seoul';
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_criteria_versions_fill_effective_at
    BEFORE INSERT ON criteria_versions
    FOR EACH ROW EXECUTE FUNCTION criteria_versions_fill_effective_at();
