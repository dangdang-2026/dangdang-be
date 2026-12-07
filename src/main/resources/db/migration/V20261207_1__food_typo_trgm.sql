-- 음식 오타 검색 (#263) — 글자 검색 0건일 때, 벡터 전에 pg_trgm 유사도로 찾는 단계
-- 12-07 측정(#263 댓글): 음절 그대로 비교하면 2~3글자 음식(김빱·떡꾹)이 0.33밖에 안 나와서, 초·중·종성으로 나눈 자모끼리 비교
--   자모 word_similarity 0.6: 오타 43개 중 1순위 40개 맞음, 틀림 1개, 음식 아닌 말 10개 중 3개에 결과
-- pg_trgm 확장은 V1에서 켜 둠 (en_US.utf8에서 한글·자모를 글자로 인식하는 것 확인)

-- 1) 자모 분해: 가-힣 음절을 호환 자모로 (떡볶이 → ㄸㅓㄱㅂㅗㄲㅇㅣ). 음절이 아닌 글자는 그대로
CREATE OR REPLACE FUNCTION food_jamo(t TEXT) RETURNS TEXT
LANGUAGE plpgsql IMMUTABLE AS $$
DECLARE
    cho  TEXT[] := string_to_array('ㄱ,ㄲ,ㄴ,ㄷ,ㄸ,ㄹ,ㅁ,ㅂ,ㅃ,ㅅ,ㅆ,ㅇ,ㅈ,ㅉ,ㅊ,ㅋ,ㅌ,ㅍ,ㅎ', ',');
    jung TEXT[] := string_to_array('ㅏ,ㅐ,ㅑ,ㅒ,ㅓ,ㅔ,ㅕ,ㅖ,ㅗ,ㅘ,ㅙ,ㅚ,ㅛ,ㅜ,ㅝ,ㅞ,ㅟ,ㅠ,ㅡ,ㅢ,ㅣ', ',');
    jong TEXT[] := string_to_array(',ㄱ,ㄲ,ㄳ,ㄴ,ㄵ,ㄶ,ㄷ,ㄹ,ㄺ,ㄻ,ㄼ,ㄽ,ㄾ,ㄿ,ㅀ,ㅁ,ㅂ,ㅄ,ㅅ,ㅆ,ㅇ,ㅈ,ㅊ,ㅋ,ㅌ,ㅍ,ㅎ', ',');
    result TEXT := '';
    c INT;
    i INT;
BEGIN
    IF t IS NULL THEN
        RETURN NULL;
    END IF;
    FOR k IN 1..length(t) LOOP
        c := ascii(substr(t, k, 1));
        IF c BETWEEN 44032 AND 55203 THEN          -- 가(AC00) ~ 힣(D7A3)
            i := c - 44032;
            result := result || cho[i / 588 + 1] || jung[(i % 588) / 28 + 1] || jong[i % 28 + 1];
        ELSE
            result := result || substr(t, k, 1);
        END IF;
    END LOOP;
    RETURN result;
END;
$$;

-- 2) 검색용 이름(search_name)을 자모로 나눈 칸. 트리거가 search_name과 같이 채움
ALTER TABLE foods ADD COLUMN search_jamo TEXT;

CREATE OR REPLACE FUNCTION food_fill_search() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    NEW.search_name := food_search_name(NEW.name);
    NEW.rep_norm := CASE WHEN NEW.rep_name IS NULL THEN NULL ELSE food_normalize(NEW.rep_name) END;
    NEW.search_jamo := food_jamo(NEW.search_name);
    RETURN NEW;
END;
$$;

-- 3) 트라이그램으로 풀리는 표기 변형은 동의어 사전에서 뺌 (21개)
-- 조건(#263 측정): 사전이 없으면 글자 검색 0건(그래야 오타 단계가 돎) + 자모 0.6 이상 + 1순위가 표준형 음식
-- 원본 이름에 그 표기가 섞여 있는 것(돈까스·소세지 등), 점수가 낮은 것(찌게·라테 등), 말이 다른 동의어(계란↔달걀)는 그대로 둠
DELETE FROM food_synonyms WHERE variant IN (
    '샤벳', '만둣국', '베이콘', '북엇국', '설농탕', '셀러드', '순댓국', '젤라토', '쵸콜릿', '고추가루',
    '모차렐라', '생선가스', '쇠불고기', '마카데미아', '메추라기알', '에스프레쏘', '오무라이스',
    '피스타치요', '헤이즐너트', '육계장', '짱아찌');

-- 4) 백필 — 사전이 바뀌었고 새 칸도 채워야 해서 전 행 다시 계산
-- ⚠️ 동의어를 추가·삭제하면 이 UPDATE를 다시 돌려야 함 (V20261202_2와 같음, search_jamo까지)
UPDATE foods SET search_name = food_search_name(name),
                 rep_norm = CASE WHEN rep_name IS NULL THEN NULL ELSE food_normalize(rep_name) END;
UPDATE foods SET search_jamo = food_jamo(search_name);

-- 5) 오타 단계가 2만 줄을 다 훑지 않게 (word_similarity의 <% 연산자가 이 인덱스를 탐)
CREATE INDEX ix_foods_search_jamo_trgm ON foods USING gin (search_jamo gin_trgm_ops);
