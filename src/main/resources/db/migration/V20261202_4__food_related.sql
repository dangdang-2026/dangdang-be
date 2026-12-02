-- 관련음식(RELATED) — 병합(정규화)은 안 하고, 검색 때 정확 결과 "뒤에 낮은 우선순위"로만 같이 보여줌 (방식 A, #244 Phase 3)
-- 예: 파스타 검색 → 파스타 음식 먼저, 그 아래에 스파게티 음식 (상하위 관계라 병합하면 스파게티 검색에 펜네가 섞이는 오검색이 남)

-- 1) food_normalize가 정규화 타입만 쓰도록 제한 (RELATED가 저장 이름을 병합하면 안 되므로 반드시 제외)
--    기존 SYNONYM/SPELLING/TYPO 결과는 그대로라 백필 불필요
CREATE OR REPLACE FUNCTION food_normalize(txt TEXT) RETURNS TEXT
LANGUAGE plpgsql STABLE AS $$
DECLARE
    r RECORD;
    s TEXT := lower(replace(txt, ' ', ''));
BEGIN
    FOR r IN SELECT variant, canonical FROM food_synonyms
             WHERE type IN ('SYNONYM', 'SPELLING', 'TYPO')
             ORDER BY length(variant) DESC, variant LOOP
        s := replace(s, r.variant, r.canonical);
    END LOOP;
    RETURN s;
END;
$$;

-- 2) RELATED 타입 허용
ALTER TABLE food_synonyms DROP CONSTRAINT ck_food_synonyms_type;
ALTER TABLE food_synonyms ADD CONSTRAINT ck_food_synonyms_type
    CHECK (type IN ('SYNONYM', 'SPELLING', 'TYPO', 'RELATED'));

-- 3) 관련음식 (variant 검색 시 canonical 음식을 낮은 순위로 같이 노출). 병합 금지라 정규화엔 안 들어감
--    파스타(상위 개념) 검색 → 스파게티(한 종류)도 아래에 보여줌. 반대 방향(스파게티→파스타)은 펜네 등이 섞여 안 넣음
INSERT INTO food_synonyms (variant, canonical, type) VALUES
    ('파스타', '스파게티', 'RELATED');
