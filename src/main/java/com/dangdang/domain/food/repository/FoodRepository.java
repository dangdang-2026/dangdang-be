package com.dangdang.domain.food.repository;

import com.dangdang.domain.food.entity.Food;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface FoodRepository extends JpaRepository<Food, String> {

    // 이름 검색. keyword는 띄어쓰기를 뺀 소문자, pattern은 그걸 LIKE용으로 감싼 값 (%·_는 미리 \로 막아 둠)
    // 동의어·표기 변형은 food_synonyms 테이블로 양쪽을 같은 표준형에 맞춰 비교 (#244). search_name·rep_norm은 트리거가 이미 정규화해 저장
    //   검색어·패턴만 food_normalize로 표준화 — WITH q AS MATERIALIZED로 질의당 딱 한 번만 계산 (안 그러면 STABLE 함수가 인라인돼 2만 행마다 호출돼 40초씩 걸림)
    // 관련음식(RELATED, #244 Phase 3): r.relp는 검색어의 관련 음식 패턴(없으면 NULL). 정확 매치가 아니면 맨 뒤 순위로만 섞음 (방식 A) — 파스타 검색 시 스파게티를 아래에
    // 검색용 이름(search_name, 단어 순서를 바꾼 이름들 포함)이나 대표식품명(rep_norm)에 들어 있으면 찾음
    // 원본 표기(name·rep_name)도 부분검색에 같이 둠 — 정규화하면 "돈까스"가 "돈가스"로만 저장돼, 부분검색 "돈까"는 완성 variant가 아니라 매칭을 놓치기 때문 (코드래빗 리뷰)
    // 순서: 정확 매치 먼저(관련음식은 뒤) → 이름이 똑같음(순서 바꾼 이름 포함) → 음식 → 원재료 → 가정식·외식 → 급식 → 프랜차이즈 → 대표식품명이 똑같음 → 이름 → 식품코드
    // 원재료(R)는 음식 뒤 (#261): "감자"로 찾으면 감자볶음·감자조림이 먼저, 감자 삶은것·말린것은 아래
    //   단, 이름이 검색어와 똑같은 원재료는 위 「이름이 똑같음」에서 이미 앞 (바나나 → 바나나 생것이 1순위, #240)
    // 이름이 똑같은 것끼리는 조각이 적은 것(재료가 덜 붙은 것) 먼저. "김치볶음밥"이면 볶음밥_김치가 볶음밥_김치_돼지고기보다 위
    // 출처를 대표식품명보다 앞에 둠. 프랜차이즈 피자 수천 개가 대표식품명이 전부 "피자"라서, 반대로 두면 가정식 피자빵이 그 뒤로 밀림
    @Query(nativeQuery = true, value = """
            WITH q AS MATERIALIZED (SELECT food_normalize(:keyword) AS k, food_normalize(:pattern) AS p),
                 r AS MATERIALIZED (SELECT '%' || (SELECT canonical FROM food_synonyms
                                                   WHERE type = 'RELATED' AND variant = (SELECT k FROM q) LIMIT 1) || '%' AS relp)
            SELECT f.* FROM foods f, q, r
            WHERE f.search_name LIKE q.p
               OR f.rep_norm LIKE q.p
               OR (r.relp IS NOT NULL AND (f.search_name LIKE r.relp OR f.rep_norm LIKE r.relp))
               OR lower(replace(f.name, ' ', '')) LIKE :pattern
               OR lower(replace(f.rep_name, ' ', '')) LIKE :pattern
            ORDER BY
               CASE WHEN f.search_name LIKE q.p OR f.rep_norm LIKE q.p THEN 0 ELSE 1 END,
               CASE WHEN position('|' || q.k || '|' IN '|' || f.search_name || '|') > 0 THEN 0 ELSE 1 END,
               CASE WHEN position('|' || q.k || '|' IN '|' || f.search_name || '|') > 0
                    THEN cardinality(string_to_array(f.name, '_')) ELSE 0 END,
               CASE WHEN f.food_code LIKE 'R%' THEN 1 ELSE 0 END,
               CASE WHEN f.origin IN (1, 3, 4) THEN 0
                    WHEN f.origin IN (5, 6, 7) THEN 1
                    ELSE 2 END,
               CASE WHEN f.rep_norm = q.k THEN 0 ELSE 1 END,
               f.name, f.food_code
            """,
            countQuery = """
            WITH q AS MATERIALIZED (SELECT food_normalize(:keyword) AS k, food_normalize(:pattern) AS p),
                 r AS MATERIALIZED (SELECT '%' || (SELECT canonical FROM food_synonyms
                                                   WHERE type = 'RELATED' AND variant = (SELECT k FROM q) LIMIT 1) || '%' AS relp)
            SELECT count(*) FROM foods f, q, r
            WHERE f.search_name LIKE q.p
               OR f.rep_norm LIKE q.p
               OR (r.relp IS NOT NULL AND (f.search_name LIKE r.relp OR f.rep_norm LIKE r.relp))
               OR lower(replace(f.name, ' ', '')) LIKE :pattern
               OR lower(replace(f.rep_name, ' ', '')) LIKE :pattern
            """)
    Page<Food> search(@Param("keyword") String keyword, @Param("pattern") String pattern, Pageable pageable);

    // 오타 검색 (#263). 글자 검색이 0건일 때만 부름 — 검색어와 검색용 이름을 둘 다 자모로 나눠 word_similarity로 비교
    // 검색어는 동의어 표준형으로 먼저 바꾼 뒤 나눔 (search_jamo도 표준형 search_name을 나눈 값)
    // <%는 pg_trgm.word_similarity_threshold(기본 0.6) 이상만 걸러 GIN 인덱스(ix_foods_search_jamo_trgm)를 탐
    //   기준값 0.6과 같아서 이것만으로도 되지만, 설정이 바뀌어도 기준이 안 흔들리게 아래에서 한 번 더 거름
    // 순서: 유사도 높은 순 → 음식 → 원재료 → 가정식·외식 → 급식 → 프랜차이즈 → 짧은 이름 → 식품코드
    @Query(nativeQuery = true, value = """
            WITH q AS MATERIALIZED (SELECT food_jamo(food_normalize(:keyword)) AS j)
            SELECT f.* FROM foods f, q
            WHERE q.j <% f.search_jamo
              AND word_similarity(q.j, f.search_jamo) >= :threshold
            ORDER BY word_similarity(q.j, f.search_jamo) DESC,
               CASE WHEN f.food_code LIKE 'R%' THEN 1 ELSE 0 END,
               CASE WHEN f.origin IN (1, 3, 4) THEN 0
                    WHEN f.origin IN (5, 6, 7) THEN 1
                    ELSE 2 END,
               length(f.name), f.food_code
            LIMIT :limit
            """)
    List<Food> searchTypo(@Param("keyword") String keyword, @Param("threshold") double threshold, @Param("limit") int limit);

    // 원재료 수 (식품코드가 R로 시작, #266 운영자 상태)
    @Query(nativeQuery = true, value = "SELECT count(*) FROM foods WHERE food_code LIKE 'R%'")
    long countRawIngredients();
}
