package com.dangdang.domain.food;

import com.dangdang.domain.food.infra.FoodListClient;
import com.dangdang.domain.food.infra.FoodListClient.Page;
import com.dangdang.domain.food.infra.FoodListClient.Row;
import com.dangdang.domain.food.service.FoodSyncService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// 식약처 전체 목록 -> foods (넣고 고치기만, 지우지 않음)
// foods에는 마이그레이션으로 넣은 진짜 데이터가 있어서, 시험 줄은 D9로 시작하는 코드만 쓰고 끝나면 지운다
@SpringBootTest
class FoodSyncFlowTest {

    static final Map<Integer, Object> pages = new HashMap<>();
    static final List<Integer> calls = new ArrayList<>();
    static final Map<Integer, Integer> failuresLeft = new HashMap<>();   // 이 쪽은 n번 실패한 뒤 성공
    static Runnable duringFetch = () -> { };                             // 받는 도중에 볼 것

    @TestConfiguration
    static class FakeMfdsList {
        @Bean
        @Primary
        FoodListClient fakeFoodListClient() {
            return (page, size) -> {
                calls.add(page);
                duringFetch.run();
                if (failuresLeft.getOrDefault(page, 0) > 0) {
                    failuresLeft.merge(page, -1, Integer::sum);
                    throw new IllegalStateException("식약처 잠깐 끊김");
                }
                Object p = pages.get(page);
                if (p instanceof RuntimeException e) {
                    throw e;
                }
                return p == null ? new Page(0, 0, List.of()) : (Page) p;
            };
        }
    }

    @Autowired FoodSyncService foodSyncService;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        pages.clear();
        calls.clear();
        failuresLeft.clear();
        duringFetch = () -> { };
        jdbc.update("DELETE FROM foods WHERE food_code LIKE 'D9%'");
    }

    @AfterEach
    void clean() {
        jdbc.update("UPDATE shedlock SET lock_until = timezone('utc', now()) WHERE name = 'foodSync'");
        jdbc.update("DELETE FROM foods WHERE food_code LIKE 'D9%'");
    }

    private static Row row(String code, String name, String kcal) {
        return new Row(code, name, "대표", "밥류", 1, null, "g", new BigDecimal("200"),
                new BigDecimal(kcal), new BigDecimal("30"), null, new BigDecimal("5"), new BigDecimal("1"),
                LocalDate.of(2026, 10, 13));
    }

    private void existing(String code, String name, int kcal) {
        jdbc.update("""
                INSERT INTO foods (food_code, name, rep_name, category, origin, base_unit, serving_amount,
                                   kcal, carb_g, protein_g, fat_g, source_version, name_embedding)
                VALUES (?, ?, '대표', '밥류', 1, 'g', 200, ?, 30, 5, 1, '2026-09-29',
                        CAST(array_fill(0.1, ARRAY[1536]) AS vector))
                """, code, name, kcal);
    }

    @Test
    void 쪽마다_받아서_새_음식은_넣고_끝까지_받으면_멈춘다() {
        pages.put(1, new Page(3, 2, List.of(row("D901-1", "시험밥", "150"))));   // 2줄 중 음식 1줄
        pages.put(2, new Page(3, 1, List.of(row("D901-2", "시험국", "40"))));

        FoodSyncService.Result result = foodSyncService.syncAll();

        assertThat(result.completed()).isTrue();
        assertThat(result.foods()).isEqualTo(2);
        assertThat(result.changed()).isEqualTo(2);
        assertThat(calls).containsExactly(1, 2);   // 다 받았으면 3쪽은 안 부름
        assertThat(jdbc.queryForObject("SELECT source_version FROM foods WHERE food_code = 'D901-1'", LocalDate.class))
                .isEqualTo(LocalDate.of(2026, 10, 13));
        assertThat(jdbc.queryForObject("SELECT sugar_g FROM foods WHERE food_code = 'D901-1'", BigDecimal.class))
                .isNull();
    }

    @Test
    void 값이_바뀐_줄만_고치고_같은_줄은_그대로() {
        existing("D901-1", "시험밥", 150);
        existing("D901-2", "시험국", 40);
        pages.put(1, new Page(2, 2, List.of(row("D901-1", "시험밥", "150"), row("D901-2", "시험국", "45"))));

        FoodSyncService.Result result = foodSyncService.syncAll();

        assertThat(result.changed()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT kcal FROM foods WHERE food_code = 'D901-2'", BigDecimal.class))
                .isEqualByComparingTo("45");
        // 값이 같은 줄은 날짜도 그대로
        assertThat(jdbc.queryForObject("SELECT source_version FROM foods WHERE food_code = 'D901-1'", LocalDate.class))
                .isEqualTo(LocalDate.of(2026, 9, 29));
    }

    @Test
    void 이름이_바뀌면_검색_이름은_다시_계산하고_이름_벡터는_비운다() {
        existing("D901-1", "시험밥", 150);
        existing("D901-2", "시험국", 40);
        pages.put(1, new Page(2, 2, List.of(row("D901-1", "시험 잡곡밥", "150"), row("D901-2", "시험국", "45"))));

        foodSyncService.syncAll();

        assertThat(jdbc.queryForObject("SELECT name_embedding IS NULL FROM foods WHERE food_code = 'D901-1'", Boolean.class))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT search_name FROM foods WHERE food_code = 'D901-1'", String.class))
                .startsWith("시험잡곡밥");   // 생성 열이 새 이름으로 다시 계산됨
        assertThat(jdbc.queryForObject("SELECT name_embedding IS NULL FROM foods WHERE food_code = 'D901-2'", Boolean.class))
                .isFalse();   // 이름이 같으면 영양값만 바뀌어도 벡터는 그대로
    }

    @Test
    void 식약처가_빈_값으로_보낸_칸은_우리_값을_그대로_둔다() {
        existing("D901-1", "시험밥", 150);   // 분류 밥류, 탄수화물 30
        Row blank = new Row("D901-1", "시험밥", null, null, 1, null, "g", new BigDecimal("200"),
                new BigDecimal("150"), null, null, new BigDecimal("5"), new BigDecimal("1"), null);
        pages.put(1, new Page(1, 1, List.of(blank)));

        FoodSyncService.Result result = foodSyncService.syncAll();

        assertThat(result.changed()).isZero();   // 빈 칸만 다르면 바뀐 게 아님
        Map<String, Object> saved = jdbc.queryForMap("SELECT category, carb_g FROM foods WHERE food_code = 'D901-1'");
        assertThat(saved.get("category")).isEqualTo("밥류");
        assertThat((BigDecimal) saved.get("carb_g")).isEqualByComparingTo("30");
    }

    @Test
    void 기준량이_비어서_오면_ml을_g로_바꾸지_않고_새_줄만_g로_넣는다() {
        existing("D901-1", "시험두유", 60);
        jdbc.update("UPDATE foods SET base_unit = 'ml' WHERE food_code = 'D901-1'");
        Row blankUnit = new Row("D901-1", "시험두유", "대표", "밥류", 1, null, null, new BigDecimal("200"),
                new BigDecimal("60"), new BigDecimal("30"), null, new BigDecimal("5"), new BigDecimal("1"), null);
        Row newBlankUnit = new Row("D901-2", "시험새음식", null, null, 1, null, null, null,
                null, null, null, null, null, null);
        pages.put(1, new Page(2, 2, List.of(blankUnit, newBlankUnit)));

        FoodSyncService.Result result = foodSyncService.syncAll();

        assertThat(result.changed()).isEqualTo(1);   // 새 줄만. 기준량만 빈 줄은 바뀐 게 아님
        assertThat(jdbc.queryForObject("SELECT base_unit FROM foods WHERE food_code = 'D901-1'", String.class))
                .isEqualTo("ml");
        assertThat(jdbc.queryForObject("SELECT base_unit FROM foods WHERE food_code = 'D901-2'", String.class))
                .isEqualTo("g");
    }

    @Test
    void 기준량이_실제로_바뀌면_고친다() {
        existing("D901-1", "시험두유", 60);   // g
        Row ml = new Row("D901-1", "시험두유", "대표", "밥류", 1, null, "ml", new BigDecimal("200"),
                new BigDecimal("60"), new BigDecimal("30"), null, new BigDecimal("5"), new BigDecimal("1"), null);
        pages.put(1, new Page(1, 1, List.of(ml)));

        assertThat(foodSyncService.syncAll().changed()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT base_unit FROM foods WHERE food_code = 'D901-1'", String.class))
                .isEqualTo("ml");
    }

    @Test
    void 실패_로그에는_요청_주소_대신_예외_종류만_남긴다() {
        // RestClient 예외 메시지에는 serviceKey가 든 주소가 통째로 들어감
        RuntimeException io = new org.springframework.web.client.ResourceAccessException(
                "I/O error on GET request for \"https://apis.data.go.kr/x?serviceKey=SECRET&pageNo=1\"");
        assertThat(FoodSyncService.reason(io)).isEqualTo("ResourceAccessException").doesNotContain("SECRET");
        // 식약처가 200으로 준 오류는 응답 메시지라 그대로
        assertThat(FoodSyncService.reason(new IllegalStateException("식약처 정상 응답 아님 - resultCode=11")))
                .contains("resultCode=11");
    }

    @Test
    void 목록에서_빠진_음식도_지우지_않는다() {
        existing("D901-9", "시험옛음식", 100);
        pages.put(1, new Page(1, 1, List.of(row("D901-1", "시험밥", "150"))));

        foodSyncService.syncAll();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM foods WHERE food_code = 'D901-9'", Long.class))
                .isEqualTo(1);
    }

    @Test
    void 잠깐_끊겨도_다시_시도해서_받는다() {
        // 4번째 시도에 성공 (운영에선 30초·1분·2분 쉬고)
        pages.put(1, new Page(1, 1, List.of(row("D901-1", "시험밥", "150"))));
        failuresLeft.put(1, 3);

        FoodSyncService.Result result = foodSyncService.syncAll();

        assertThat(result.completed()).isTrue();
        assertThat(calls).containsExactly(1, 1, 1, 1);
    }

    @Test
    void 중간_쪽이_네_번_실패해도_건너뛰고_뒤쪽까지_받는다() {
        // #266: 2쪽에서 멈추면 뒤쪽(원재료)이 하나도 안 들어옴
        pages.put(1, new Page(1500, 500, List.of(row("D901-1", "시험밥", "150"))));
        pages.put(2, new IllegalStateException("식약처 정상 응답 아님"));
        pages.put(3, new Page(1500, 500, List.of(row("D901-3", "시험원재료", "50"))));

        FoodSyncService.Result result = foodSyncService.syncAll();

        assertThat(result.completed()).isFalse();   // 2쪽은 끝내 못 받음
        assertThat(calls).containsExactly(1, 2, 2, 2, 2, 3, 2, 2, 2, 2);   // 끝까지 간 뒤 2쪽만 다시
        assertThat(jdbc.queryForObject("SELECT count(*) FROM foods WHERE food_code IN ('D901-1', 'D901-3')", Long.class))
                .isEqualTo(2);
    }

    @Test
    void 건너뛴_쪽을_마지막에_받으면_끝까지_받은_것() {
        pages.put(1, new Page(1500, 500, List.of(row("D901-1", "시험밥", "150"))));
        pages.put(2, new Page(1500, 500, List.of(row("D901-2", "시험국", "40"))));
        pages.put(3, new Page(1500, 500, List.of(row("D901-3", "시험원재료", "50"))));
        failuresLeft.put(2, 4);   // 가는 길엔 4번 다 실패, 마지막에 다시 받을 땐 성공

        FoodSyncService.Result result = foodSyncService.syncAll();

        assertThat(result.completed()).isTrue();
        assertThat(result.received()).isEqualTo(1500);
        assertThat(result.foods()).isEqualTo(3);
        assertThat(calls).containsExactly(1, 2, 2, 2, 2, 3, 2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM foods WHERE food_code LIKE 'D901-%'", Long.class))
                .isEqualTo(3);
    }

    @Test
    void 마지막_쪽이_실패해도_없는_쪽은_안_부르고_그_쪽만_다시_받는다() {
        pages.put(1, new Page(1000, 500, List.of(row("D901-1", "시험밥", "150"))));
        pages.put(2, new Page(1000, 500, List.of(row("D901-2", "시험원재료", "50"))));
        failuresLeft.put(2, 4);

        FoodSyncService.Result result = foodSyncService.syncAll();

        assertThat(result.completed()).isTrue();
        assertThat(calls).containsExactly(1, 2, 2, 2, 2, 2);   // 3쪽(없는 쪽)은 안 부름
    }

    @Test
    void 잠금은_10분씩_잡고_끝나면_푼다() {
        // 도는 동안 KeepAliveLockProvider가 5분마다 늘림. 서버가 죽으면 10분 안에 풀림 (전엔 3시간 고정)
        List<Double> minutesLeft = new ArrayList<>();
        duringFetch = () -> minutesLeft.add(jdbc.queryForObject(
                "SELECT EXTRACT(EPOCH FROM lock_until - timezone('utc', now())) / 60 FROM shedlock WHERE name = 'foodSync'",
                Double.class));
        pages.put(1, new Page(1, 1, List.of(row("D901-1", "시험밥", "150"))));

        foodSyncService.syncAll();

        assertThat(minutesLeft).singleElement().satisfies(m -> assertThat(m).isBetween(9.0, 10.1));
        assertThat(jdbc.queryForObject(
                "SELECT lock_until <= timezone('utc', now()) FROM shedlock WHERE name = 'foodSync'", Boolean.class))
                .isTrue();   // 끝나면 바로 풂
    }

    @Test
    void 연속_다섯_쪽이_실패하면_식약처가_죽은_걸로_보고_멈춘다() {
        pages.put(1, new Page(5000, 500, List.of(row("D901-1", "시험밥", "150"))));
        for (int page = 2; page <= 6; page++) {
            pages.put(page, new IllegalStateException("식약처 정상 응답 아님"));
        }

        FoodSyncService.Result result = foodSyncService.syncAll();

        assertThat(result.completed()).isFalse();
        assertThat(calls).hasSize(1 + 5 * 4).doesNotContain(7);   // 7쪽부터는 안 부르고, 다시 받기도 안 함
        assertThat(jdbc.queryForObject("SELECT count(*) FROM foods WHERE food_code = 'D901-1'", Long.class))
                .isEqualTo(1);   // 받은 데까지는 남김
    }

    @Test
    void 칸에_안_들어가는_큰_값과_긴_이름은_다듬는다() {
        Row big = new Row("D901-3", "가".repeat(120), null, "분류".repeat(20), 2, null, "ml", new BigDecimal("2000000"),
                new BigDecimal("100000"), null, null, null, null, null);
        pages.put(1, new Page(1, 1, List.of(big)));

        foodSyncService.syncAll();

        Map<String, Object> saved = jdbc.queryForMap(
                "SELECT length(name) n, length(category) c, serving_amount, kcal, source_version FROM foods WHERE food_code = 'D901-3'");
        assertThat(saved.get("n")).isEqualTo(100);
        assertThat(saved.get("c")).isEqualTo(30);
        assertThat(saved.get("serving_amount")).isNull();
        assertThat(saved.get("kcal")).isNull();
        assertThat(saved.get("source_version")).isNotNull();   // 날짜가 없으면 받은 날
    }
}
