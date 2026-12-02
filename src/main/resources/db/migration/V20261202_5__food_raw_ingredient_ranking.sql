-- 원재료 생것 검색 랭킹 보정 (#252 / #240)
-- 동기화가 "배, 돌배, 생것"을 "배_돌배_생것"으로 넣는데, search_name에 "배" 단독 토큰이 없어
-- "배"·"바나나" 검색 시 생것이 가공식품에 밀림 (팀원 가설이 맞았음)
-- 맨 끝 조각이 "생것"이면 첫 조각(종류: 배·바나나)을 토큰으로 더해, 생것이 그 이름으로 "정확 토큰" 매치되게 함
CREATE OR REPLACE FUNCTION food_search_name(name TEXT) RETURNS TEXT
LANGUAGE plpgsql STABLE AS $$
DECLARE
    n TEXT := food_normalize(name);
    a TEXT[] := array_remove(string_to_array(n, '_'), '');
BEGIN
    RETURN concat_ws('|',
        n,
        array_to_string(a, ''),
        (SELECT string_agg(a[k] || a[1], '|' ORDER BY k) FROM generate_subscripts(a, 1) k WHERE k > 1),
        CASE WHEN cardinality(a) > 2
             THEN (SELECT string_agg(a[k], '' ORDER BY k) FROM generate_subscripts(a, 1) k WHERE k > 1) || a[1] END,
        CASE WHEN cardinality(a) > 2
             THEN (SELECT string_agg(a[k], '' ORDER BY k DESC) FROM generate_subscripts(a, 1) k) END,
        -- 생것이면 종류(첫 조각)를 단독 토큰으로: "바나나_생것" → "바나나"로도 정확 매치
        CASE WHEN cardinality(a) > 1 AND a[cardinality(a)] = '생것' THEN a[1] END);
END;
$$;

-- 이미 들어온 생것 행의 search_name 재계산 (로컬엔 생것이 없어 no-op, 운영에서 동기화로 들어오면 트리거가 처리)
UPDATE foods SET search_name = food_search_name(name) WHERE name LIKE '%생것';
