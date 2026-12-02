-- 음식 검색 동의어·체계적 표기 변형 정규화 (#239)
-- 검색어와 저장 이름(search_name)을 "같은 표준형"으로 바꿔서 양방향으로 맞춤
--   예: 계란말이 → 달걀말이, 오뎅국 → 어묵국, 돈까스 → 돈가스, 자장면 → 짜장면, 순댓국 → 순대국
-- 여기에 두는 건 두 가지뿐: ① 진짜 동의어(다른 단어, 같은 뜻: 계란/달걀, 오뎅/어묵) ② 체계적 표기 변형(된소리·사이시옷·복수 표준)
--   흔한 1~2글자 오타(육계장, 떡복이 등)는 끝이 없어 여기 안 넣고, 글자 검색이 0건일 때 벡터 유사 검색(#241)이 받아 줌
-- 목록은 이 함수 한 곳에서만 관리 (앱에는 정규화 지식 없음). 새 쌍은 여기에 한 줄 추가하고 search_name만 다시 생성하면 됨
-- 생성 열(search_name)이 IMMUTABLE 식을 요구해서 테이블 조회가 아닌 함수에 하드코딩함
CREATE OR REPLACE FUNCTION food_normalize(txt TEXT) RETURNS TEXT
LANGUAGE sql IMMUTABLE AS $$
    SELECT replace(replace(replace(replace(replace(replace(replace(replace(
        txt,
        '오뎅',   '어묵'),     -- 동의어: 일본말 → 표준어
        '계란',   '달걀'),     -- 동의어: 계란말이·계란찜·삶은계란 전부
        '돈까스', '돈가스'),   -- 표기: 된소리
        '순댓국', '순대국'),   -- 표기: 사이시옷 (DB는 순대국을 씀)
        '북엇국', '북어국'),   -- 표기: 사이시옷 (DB는 북어국)
        '만둣국', '만두국'),   -- 표기: 사이시옷 (DB는 만두국)
        '황탯국', '황태국'),   -- 표기: 사이시옷 (DB는 황태국)
        '자장',   '짜장')      -- 표기: 복수 표준 (DB에 자장·짜장 둘 다 있어 합쳐 찾음)
$$;

-- search_name 생성에 정규화를 끼움 (저장 토큰을 표준형으로 통일)
-- 기존 V20261118_3의 food_search_name과 로직은 같고, 입력 이름에 food_normalize만 먼저 적용
-- 생성 열이 이 함수에 묶여 있어 바로 교체가 안 되므로, 열을 내렸다가 새 함수로 다시 생성 (전 행 재계산)
ALTER TABLE foods DROP COLUMN search_name;

CREATE OR REPLACE FUNCTION food_search_name(name TEXT) RETURNS TEXT
LANGUAGE sql IMMUTABLE AS $$
    SELECT concat_ws('|',
        s.n,
        array_to_string(s.a, ''),
        (SELECT string_agg(s.a[k] || s.a[1], '|' ORDER BY k) FROM generate_subscripts(s.a, 1) k WHERE k > 1),
        CASE WHEN cardinality(s.a) > 2
             THEN (SELECT string_agg(s.a[k], '' ORDER BY k) FROM generate_subscripts(s.a, 1) k WHERE k > 1) || s.a[1] END,
        CASE WHEN cardinality(s.a) > 2
             THEN (SELECT string_agg(s.a[k], '' ORDER BY k DESC) FROM generate_subscripts(s.a, 1) k) END)
    FROM (SELECT food_normalize(lower(replace(name, ' ', ''))) AS n,
                 array_remove(string_to_array(food_normalize(lower(replace(name, ' ', ''))), '_'), '') AS a) s
$$;

ALTER TABLE foods ADD COLUMN search_name TEXT GENERATED ALWAYS AS (food_search_name(name)) STORED;
