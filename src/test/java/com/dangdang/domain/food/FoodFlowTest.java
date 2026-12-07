package com.dangdang.domain.food;

import com.dangdang.domain.user.entity.User;
import com.dangdang.domain.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 음식 검색 흐름 테스트. foods는 마이그레이션으로 넣은 식약처 데이터(2026-09-29 기준)를 그대로 씀
// 식품코드 두 번째 글자 = 식품기원코드 (D1 가정식, D2 프랜차이즈, D3 외식 …)
@SpringBootTest
@AutoConfigureMockMvc
class FoodFlowTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    Cookie access;

    @BeforeEach
    void loginFirst() throws Exception {
        userRepository.save(User.ofEmail("jisu@x.com", "테스트", passwordEncoder.encode("abcd1234"), Instant.now()));
        access = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"jisu@x.com\",\"password\":\"abcd1234\"}"))
                .andReturn().getResponse().getCookie("ACCESS_TOKEN");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM users");
        redis.getConnectionFactory().getConnection().serverCommands().flushDb();
    }

    @Test
    void 이름이_똑같은_가정식이_먼저_나오고_영양값은_1인분_기준() throws Exception {
        // 쫄면 (가정식): 1인분 550g, 100g당 129kcal · 탄수화물 23.26g · 당류 3.51g
        mvc.perform(get("/api/foods").cookie(access).param("q", "쫄면"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].foodCode").value("D103-173000000-0001"))
                .andExpect(jsonPath("$.data.items[0].name").value("쫄면"))
                .andExpect(jsonPath("$.data.items[0].origin").value("HOME"))
                .andExpect(jsonPath("$.data.items[0].maker").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].servingG").value(550.0))
                .andExpect(jsonPath("$.data.items[0].servingUnit").value("g"))
                .andExpect(jsonPath("$.data.items[0].kcal").value(709.5))
                .andExpect(jsonPath("$.data.items[0].carbG").value(127.9))
                .andExpect(jsonPath("$.data.items[0].sugarG").value(19.3))
                .andExpect(jsonPath("$.data.items[0].sourceVersion").value("2026-09-29"))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(20));
    }

    @Test
    void 띄어쓰기는_무시한다() throws Exception {
        mvc.perform(get("/api/foods").cookie(access).param("q", " 쫄 면 "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].foodCode").value("D103-173000000-0001"));
    }

    @Test
    void 순서가_바뀐_식약처_이름도_사람이_부르는_순서로_찾는다() throws Exception {
        // 식약처 이름은 "볶음밥_김치", "김치찌개_참치"처럼 종류_재료 순서
        // 재료가 더 붙은 볶음밥_김치_돼지고기보다 볶음밥_김치(가정식·외식 2줄)가 먼저
        mvc.perform(get("/api/foods").cookie(access).param("q", "김치볶음밥"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].foodCode").value("D101-017070000-0001"))
                .andExpect(jsonPath("$.data.items[0].name").value("볶음밥_김치"))
                .andExpect(jsonPath("$.data.items[1].name").value("볶음밥_김치"));
        // 다른 앱에서 복사한 특수 공백(줄바꿈 없는 공백·전각 공백)도 띄어쓰기처럼 무시
        mvc.perform(get("/api/foods").cookie(access).param("q", "김치 볶음　밥"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].foodCode").value("D101-017070000-0001"));
        mvc.perform(get("/api/foods").cookie(access).param("q", "참치 김치찌개"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].foodCode").value("D106-266250000-0001"))
                .andExpect(jsonPath("$.data.items[0].name").value("김치찌개_참치"));
    }

    @Test
    void 조각이_여러_개면_재료를_적힌_순서대로_붙여도_찾는다() throws Exception {
        // 샌드위치_햄_치즈 → 햄치즈샌드위치, 무국_소고기_두부 → 소고기두부무국, 김밥_참치_김치 → 참치김치김밥
        String[][] cases = {
                {"햄치즈샌드위치", "D302-096434400-0002"},
                {"소고기두부무국", "D605-219241700-0001"},
                {"참치김치김밥", "D401-007455900-0001"},
        };
        for (String[] c : cases) {
            mvc.perform(get("/api/foods").cookie(access).param("q", c[0]))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items[*].foodCode", hasItem(c[1])));
        }
    }

    // 검색해서 응답 본문(JSON 문자열)을 돌려줌
    private String search(String q) throws Exception {
        return mvc.perform(get("/api/foods").cookie(access).param("q", q))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void 동의어_표기_오타도_표준형과_같은_결과를_준다() throws Exception {
        // food_synonyms 테이블(variant→canonical)로 검색어·저장 이름을 같은 표준형에 맞춰 양방향으로 찾음 (#244)
        // 동의어(계란/달걀, 오뎅/어묵) + 체계적 표기(돈까스, 소세지, 자장/짜장) + 흔한 오타(찌게/찌개)
        String[][] pairs = {
                {"계란말이", "달걀말이"},
                {"오뎅", "어묵"},
                {"돈까스", "돈가스"},
                {"소세지", "소시지"},   // 순댓국은 사전에서 빼고 오타 단계(#263)로 찾음 — FoodSimilarFlowTest
                {"자장", "짜장"},
                {"김치찌게", "김치찌개"},
        };
        for (String[] p : pairs) {
            String variant = search(p[0]);
            String canonical = search(p[1]);
            int cTotal = com.jayway.jsonpath.JsonPath.read(canonical, "$.data.totalElements");
            int vTotal = com.jayway.jsonpath.JsonPath.read(variant, "$.data.totalElements");
            assertThat(cTotal).as("표준형 %s 결과", p[1]).isGreaterThan(0);
            assertThat(vTotal).as("%s = %s 결과 수", p[0], p[1]).isEqualTo(cTotal);
            assertThat((String) com.jayway.jsonpath.JsonPath.read(variant, "$.data.items[0].foodCode"))
                    .as("%s = %s 1순위", p[0], p[1])
                    .isEqualTo(com.jayway.jsonpath.JsonPath.read(canonical, "$.data.items[0].foodCode"));
        }
    }

    @Test
    void 원본_표기_부분검색도_유지된다() throws Exception {
        // search_name은 정규화 형태(돈가스)만 저장하지만, 원본 표기(돈까스)도 부분검색 대상이라 "돈까" 부분검색이 복구됨 (코드래빗 리뷰)
        String res = search("돈까");
        assertThat((int) com.jayway.jsonpath.JsonPath.read(res, "$.data.totalElements")).isGreaterThan(0);
        assertThat((String) com.jayway.jsonpath.JsonPath.read(res, "$.data.items[*].name").toString()).contains("돈까스");
    }

    @Test
    void 카탈로그_동의어도_양방향으로_찾는다() throws Exception {
        // Phase 2에서 실제 DB와 대조·안전검증한 대표 쌍 (외래어 표기·방언·오타). canonical은 DB 다수형
        String[][] pairs = {
                {"소세지", "소시지"}, {"케익", "케이크"}, {"쥬스", "주스"}, {"라테", "라떼"},
                {"아구", "아귀"}, {"도마도", "토마토"}, {"바게뜨", "바게트"},
                {"캐러멜", "카라멜"}, {"요구르트", "요거트"}, {"스트로베리", "딸기"},
        };
        for (String[] p : pairs) {
            String variant = search(p[0]);
            String canonical = search(p[1]);
            int cTotal = com.jayway.jsonpath.JsonPath.read(canonical, "$.data.totalElements");
            int vTotal = com.jayway.jsonpath.JsonPath.read(variant, "$.data.totalElements");
            assertThat(cTotal).as("표준형 %s 결과", p[1]).isGreaterThan(0);
            assertThat(vTotal).as("%s = %s 결과 수", p[0], p[1]).isEqualTo(cTotal);
        }
    }

    @Test
    void 생과일_원재료는_가공식품보다_먼저_나온다() throws Exception {
        // 식약처 원재료 "바나나, 생것" → 동기화가 "바나나_생것"로 넣음 (#252). "바나나" 검색 시 생바나나가 스무디·와플보다 먼저 (#240)
        // 트리거가 search_name에 "바나나" 단독 토큰을 넣어 정확 토큰 매치가 됨
        jdbc.update("INSERT INTO foods(food_code,name,rep_name,category,origin,base_unit,serving_amount,kcal,source_version) "
                + "VALUES('R121-TEST','바나나_생것','바나나','과일류',1,'g',100,80,'2026-01-01')");
        try {
            String res = search("바나나");
            // 생바나나(정확 토큰 '바나나')가 1순위 — 수정 전에는 스무디·와플 뒤로 밀렸음
            assertThat((String) com.jayway.jsonpath.JsonPath.read(res, "$.data.items[0].foodCode")).isEqualTo("R121-TEST");
        } finally {
            jdbc.update("DELETE FROM foods WHERE food_code='R121-TEST'");
        }
    }

    @Test
    void 원재료는_이름이_똑같을_때만_앞이고_나머지는_음식_뒤로() throws Exception {
        // 원재료 전부 받기 (#261): "가자미"로 찾으면 가자미 생것(정확 토큰)은 1순위, 가자미 구운것은 가자미구이·조림 같은 음식 뒤
        // 구운것은 대표식품명이 검색어와 똑같아(rep_norm = 가자미) 원재료 순서가 없으면 음식보다 앞에 섞였음
        jdbc.update("INSERT INTO foods(food_code,name,rep_name,category,origin,base_unit,serving_amount,kcal,source_version) VALUES"
                + "('R110-TEST1','가자미_생것','가자미','어패류',1,'g',100,90,'2026-01-01'),"
                + "('R110-TEST2','가자미_구운것','가자미','어패류',2,'g',100,140,'2026-01-01')");
        try {
            String res = mvc.perform(get("/api/foods").cookie(access).param("q", "가자미").param("size", "100"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            List<String> codes = com.jayway.jsonpath.JsonPath.read(res, "$.data.items[*].foodCode");
            assertThat(codes.getFirst()).isEqualTo("R110-TEST1");
            int grilled = codes.indexOf("R110-TEST2");
            int lastDish = -1;
            for (int i = 0; i < codes.size(); i++) {
                if (codes.get(i).startsWith("D")) lastDish = i;
            }
            assertThat(lastDish).as("가자미 음식이 결과에 있음").isPositive();
            assertThat(grilled).as("구운것은 모든 음식 뒤").isGreaterThan(lastDish);
            // 보이는 이름은 「종류 (상태)」
            assertThat((String) com.jayway.jsonpath.JsonPath.read(res, "$.data.items[0].displayName")).isEqualTo("가자미 (생것)");
            // 원재료는 기원 코드와 상관없이 INGREDIENT — 기원 1(생것)도, 기원 2(구운것, R2 수산물처럼)도 (2면 FRANCHISE로 보였음)
            assertThat((String) com.jayway.jsonpath.JsonPath.read(res, "$.data.items[0].origin")).isEqualTo("INGREDIENT");
            assertThat((String) com.jayway.jsonpath.JsonPath.read(res, "$.data.items[" + grilled + "].origin")).isEqualTo("INGREDIENT");
        } finally {
            jdbc.update("DELETE FROM foods WHERE food_code IN ('R110-TEST1','R110-TEST2')");
        }
    }

    @Test
    void 관련음식은_정확_결과_뒤에_낮은_순위로_섞인다() throws Exception {
        // 파스타 검색 → 파스타 음식(정확)이 먼저, 스파게티(관련)도 아래에 같이 나옴. 병합(정규화)은 아님 — 방식 A (#244 Phase 3)
        String pasta = mvc.perform(get("/api/foods").cookie(access).param("q", "파스타").param("size", "100"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        // 1순위는 정확 매치(이름에 파스타)
        assertThat((String) com.jayway.jsonpath.JsonPath.read(pasta, "$.data.items[0].name")).contains("파스타");
        // 관련 확장으로 스파게티만 있는 음식(스파게티_미트볼, 이름에 파스타 없음)도 결과에 포함됨
        String codes = com.jayway.jsonpath.JsonPath.read(pasta, "$.data.items[*].foodCode").toString();
        assertThat(codes).as("관련 음식(스파게티_미트볼) 포함").contains("D103-161220000-0001");
        // 정확(27) + 관련(스파게티만 48)이 합쳐져 정확만 있을 때보다 많음
        assertThat((int) com.jayway.jsonpath.JsonPath.read(pasta, "$.data.totalElements")).isGreaterThan(27);
        // 정확(이름에 파스타)이 전부 먼저, 관련(파스타 없음)이 전부 뒤 — 두 블록이 안 섞임
        List<String> names = com.jayway.jsonpath.JsonPath.read(pasta, "$.data.items[*].name");
        int firstRelated = -1;
        for (int i = 0; i < names.size(); i++) {
            if (!names.get(i).contains("파스타")) { firstRelated = i; break; }
        }
        assertThat(firstRelated).as("정확 매치가 앞에 존재").isGreaterThan(0);
        assertThat(names.subList(firstRelated, names.size())).as("경계 뒤는 전부 관련(파스타 없음)")
                .noneMatch(n -> n.contains("파스타"));
    }

    @Test
    void 제외한_위험_변형은_엉뚱하게_오염되지_않는다() throws Exception {
        // 커리→카레는 '치커리'(chicory)에 박혀서 제외함. 치커리 음식이 그대로 검색돼야 함(치카레로 안 바뀜)
        String chicory = search("치커리");
        assertThat((int) com.jayway.jsonpath.JsonPath.read(chicory, "$.data.totalElements")).isGreaterThan(0);
        assertThat(chicory).contains("치커리");
        // 피치→복숭아도 '크리스피치즈'에 박혀서 제외함. 크리스피 음식이 그대로 검색돼야 함
        String crispy = search("크리스피");
        assertThat((int) com.jayway.jsonpath.JsonPath.read(crispy, "$.data.totalElements")).isGreaterThan(0);
    }

    @Test
    void 동의어는_복합명과_띄어쓰기에도_적용된다() throws Exception {
        // 식약처 이름은 "라면_달걀"(종류_재료). "계란 라면"(동의어 + 띄어쓰기 + 순서 바꿈)으로도 찾아야 함
        String spaced = search("계란 라면");
        String canonical = search("달걀라면");
        assertThat((int) com.jayway.jsonpath.JsonPath.read(spaced, "$.data.totalElements")).isGreaterThan(0);
        assertThat((int) com.jayway.jsonpath.JsonPath.read(spaced, "$.data.totalElements"))
                .isEqualTo(com.jayway.jsonpath.JsonPath.read(canonical, "$.data.totalElements"));
        assertThat((String) com.jayway.jsonpath.JsonPath.read(spaced, "$.data.items[*].name").toString())
                .contains("라면_달걀");
    }

    @Test
    void 화면_이름은_사람이_부르는_순서로_준다() throws Exception {
        // {식품코드, 식약처 이름 → 화면 이름}
        String[][] cases = {
                {"D101-017070000-0001", "김치볶음밥"},                      // 볶음밥_김치 (조각끼리 붙여 씀)
                {"D302-096434400-0002", "샌드위치 (햄, 치즈)"},            // 샌드위치_햄_치즈 (재료 둘 이상은 괄호)
                {"D614-637144300-0001", "채소부추무침"},                    // 부추무침_부추_채소 (종류에 든 "부추"는 뺌)
                {"D414-609470000-0001", "굴무침 (무)"},                     // 굴무침_무 (재료가 전부 빠지면 괄호로 남김)
                {"D103-144515500-0001", "회냉면 (홍어)"},                   // 냉면_회냉면_홍어 (종류를 품은 조각이 이름)
                {"D110-476260000-0001", "새송이버섯볶음"},                  // 버섯볶음_새송이버섯 (2글자 겹치면 한 단어)
                {"D102-116190000-0001", "사과파이"},                        // 파이/만주_사과파이 (뒤 조각에 종류가 들어 있음)
                {"D513-615030000-0001", "쑥갓나물 (고춧가루)"},             // 쑥갓나물_고춧가루 (양념은 괄호)
                {"D303-164000000-0001", "쫄우동 (간편조리세트)"},           // 우동_간편조리세트_쫄우동
                {"D201-013000000-0001", "스파이시 씨푸드 리조또"},          // 프랜차이즈는 상품명만
                {"D103-173000000-0001", "쫄면"},                            // _ 없으면 그대로
        };
        for (String[] c : cases) {
            mvc.perform(get("/api/foods/" + c[0]).cookie(access))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.displayName").value(c[1]));
        }
        // 원래 이름(name)은 식약처 그대로 남음
        mvc.perform(get("/api/foods/D101-017070000-0001").cookie(access))
                .andExpect(jsonPath("$.data.name").value("볶음밥_김치"));
    }

    @Test
    void 구분자_기호만_검색하면_빈_목록() throws Exception {
        // |는 검색용 이름의 구분자라 검색어에서 빼고, 남는 글자가 없으면 빈 결과
        mvc.perform(get("/api/foods").cookie(access).param("q", "|"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test
    void 음료는_ml_단위로_준다() throws Exception {
        // 라떼 (외식): 1인분 500ml, 100ml당 탄수화물 13.26g
        mvc.perform(get("/api/foods").cookie(access).param("q", "라떼"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].foodCode").value("D320-723000000-0001"))
                .andExpect(jsonPath("$.data.items[0].origin").value("RESTAURANT"))
                .andExpect(jsonPath("$.data.items[0].servingUnit").value("ml"))
                .andExpect(jsonPath("$.data.items[0].servingG").value(500.0))
                .andExpect(jsonPath("$.data.items[0].carbG").value(66.3));
    }

    @Test
    void 모르는_영양값은_0이_아니라_null() throws Exception {
        // 프랜차이즈 리조또: 탄수화물 값이 원본에 없음
        mvc.perform(get("/api/foods").cookie(access).param("q", "리소토/리조또_스파이시 씨푸드 리조또"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].foodCode").value("D201-013000000-0001"))
                .andExpect(jsonPath("$.data.items[0].origin").value("FRANCHISE"))
                .andExpect(jsonPath("$.data.items[0].maker").value("할리스"))
                .andExpect(jsonPath("$.data.items[0].kcal").value(356.7))
                .andExpect(jsonPath("$.data.items[0].carbG").value(nullValue()));
    }

    @Test
    void 일인분_양을_모르면_servingG는_null이고_영양값은_100g당() throws Exception {
        mvc.perform(get("/api/foods").cookie(access).param("q", "수유김밥"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].foodCode").value("D301-007000000-0001"))
                .andExpect(jsonPath("$.data.items[0].servingG").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].kcal").value(128.0))
                .andExpect(jsonPath("$.data.items[0].carbG").value(21.4));
    }

    @Test
    void 프랜차이즈는_일반_음식_뒤에_나온다() throws Exception {
        // 피자 검색 결과 중 프랜차이즈가 아닌 음식은 36개 (피자빵 포함). 프랜차이즈 피자 수천 개보다 전부 먼저 나와야 함
        mvc.perform(get("/api/foods").cookie(access).param("q", "피자").param("size", "36"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(36)))
                .andExpect(jsonPath("$.data.items[*].foodCode", everyItem(not(startsWith("D2")))))
                .andExpect(jsonPath("$.data.items[*].name", hasItem("피자빵")))
                .andExpect(jsonPath("$.data.hasNext").value(true));
        mvc.perform(get("/api/foods").cookie(access).param("q", "피자").param("size", "1").param("page", "36"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].foodCode", startsWith("D2")));
    }

    @Test
    void 페이지를_넘기면_다음_결과가_나온다() throws Exception {
        String first = mvc.perform(get("/api/foods").cookie(access).param("q", "김치").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.totalElements", greaterThan(2)))
                .andExpect(jsonPath("$.data.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();
        String firstCode = com.jayway.jsonpath.JsonPath.read(first, "$.data.items[0].foodCode");
        mvc.perform(get("/api/foods").cookie(access).param("q", "김치").param("size", "2").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.items[0].foodCode").value(not(firstCode)));
    }

    @Test
    void 결과가_없으면_빈_목록() throws Exception {
        mvc.perform(get("/api/foods").cookie(access).param("q", "없는음식이름xyz"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.totalElements").value(0))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    @Test
    void 검색어의_퍼센트는_글자_그대로_찾는다() throws Exception {
        // %를 LIKE 와일드카드로 두면 전부 걸림. 이름에 %가 든 음식은 없음
        mvc.perform(get("/api/foods").cookie(access).param("q", "%"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test
    void 잘못된_값이면_400() throws Exception {
        String[][] cases = {
                {"q", "   "},              // 공백만
                {"q", "가".repeat(101)},    // 101자
        };
        for (String[] c : cases) {
            mvc.perform(get("/api/foods").cookie(access).param(c[0], c[1]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        }
        String[][] paging = {{"size", "0"}, {"size", "101"}, {"page", "-1"}, {"page", "10001"}, {"page", "2147483647"}};
        for (String[] c : paging) {
            mvc.perform(get("/api/foods").cookie(access).param("q", "김치").param(c[0], c[1]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        }
        mvc.perform(get("/api/foods").cookie(access))   // q 없음
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
    }

    @Test
    void 주식_여부는_분류와_대표식품명으로_정한다() throws Exception {
        // {식품코드, 주식 여부}
        String[][] cases = {
                {"D101-004160000-0001", "true"},    // 국밥_돼지머리 (밥류)
                {"D103-173000000-0001", "true"},    // 쫄면 (면 및 만두류)
                {"D102-100000000-0001", "true"},    // 식빵 (빵 및 과자류 중 끼니 빵)
                {"D102-096060000-0001", "true"},    // 샌드위치_닭가슴살
                {"D102-110110000-0001", "false"},   // 케이크_롤케이크 (빵 및 과자류지만 간식)
                {"D104-185060000-0001", "false"},   // 스프_양송이버섯 (죽 및 스프류지만 국물)
                {"D105-199000000-0001", "false"},   // 갈비탕 (국 및 탕류)
                {"D103-150030000-0001", "false"},   // 만두_군만두 (면 및 만두류지만 반찬)
                {"D103-167000000-0001", "false"},   // 월남쌈 (면 및 만두류지만 반찬)
                {"D103-146000000-0001", "true"},    // 떡만두국 (만두가 들어가도 국은 끼니)
        };
        for (String[] c : cases) {
            mvc.perform(get("/api/foods/" + c[0]).cookie(access))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.isStaple").value(Boolean.parseBoolean(c[1])));
        }
        // 검색 결과에도 같은 칸
        mvc.perform(get("/api/foods").param("q", "식빵").cookie(access))
                .andExpect(jsonPath("$.data.items[0].isStaple").value(true));
    }

    @Test
    void 음식_상세와_검색에_표시_단위가_온다() throws Exception {
        String[][] cases = {
                {"D103-173000000-0001", "그릇"},    // 쫄면 (면 및 만두류)
                {"D103-150030000-0001", "인분"},    // 만두_군만두 (여러 개)
                {"D105-199000000-0001", "그릇"},    // 갈비탕 (국 및 탕류)
                {"D102-110110000-0001", "개"},      // 케이크_롤케이크 (빵 및 과자류)
                {"D301-022000000-0001", "인분"},    // 쌀밥이지만 1인분 100g (반 공기라 공기 아님, PR #178 리뷰)
        };
        for (String[] c : cases) {
            mvc.perform(get("/api/foods/" + c[0]).cookie(access))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.unitLabel").value(c[1]));
        }
        mvc.perform(get("/api/foods").param("q", "식빵").cookie(access))
                .andExpect(jsonPath("$.data.items[0].unitLabel").value("개"));       // 식빵 (빵 및 과자류)
    }

    @Test
    void 상세는_검색_결과와_같은_모양() throws Exception {
        mvc.perform(get("/api/foods/D103-173000000-0001").cookie(access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.foodCode").value("D103-173000000-0001"))
                .andExpect(jsonPath("$.data.name").value("쫄면"))
                .andExpect(jsonPath("$.data.servingG").value(550.0))
                .andExpect(jsonPath("$.data.servingUnit").value("g"))
                .andExpect(jsonPath("$.data.kcal").value(709.5))
                .andExpect(jsonPath("$.data.carbG").value(127.9))
                .andExpect(jsonPath("$.data.sugarG").value(19.3))
                .andExpect(jsonPath("$.data.sourceVersion").value("2026-09-29"));
        // 모르는 영양값은 상세에서도 null
        mvc.perform(get("/api/foods/D201-013000000-0001").cookie(access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.carbG").value(nullValue()));
    }

    @Test
    void 없는_식품코드면_404() throws Exception {
        mvc.perform(get("/api/foods/D999-000000000-0000").cookie(access))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("FOOD_40401"));
        // 대소문자도 그대로 비교함 (코드를 바꿔 찾지 않음)
        mvc.perform(get("/api/foods/d103-173000000-0001").cookie(access))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("FOOD_40401"));
    }

    @Test
    void 식품코드가_30자를_넘으면_400() throws Exception {
        mvc.perform(get("/api/foods/" + "D".repeat(31)).cookie(access))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
    }

    @Test
    void 로그인_안_하면_401() throws Exception {
        mvc.perform(get("/api/foods").param("q", "김치"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/foods/D103-173000000-0001"))
                .andExpect(status().isUnauthorized());
    }
}
