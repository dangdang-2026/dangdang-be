package com.dangdang.domain.food.entity;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

// 원재료(식품코드 R…) 보이는 이름·주식·단위 (#261). 이름은 동기화가 쉼표를 _로 바꾼 모양 (바나나, 생것 → 바나나_생것)
// DB 없이 규칙만 봄. 같은 이름 모양의 음식(D…)은 예전 규칙 그대로인지도 같이 봄
class FoodRawIngredientTest {

    private static Food food(String code, String name, int origin, String category, String repName) {
        Food f = new Food();   // 기본 생성자는 protected라 같은 패키지 테스트에서만
        ReflectionTestUtils.setField(f, "foodCode", code);
        ReflectionTestUtils.setField(f, "name", name);
        ReflectionTestUtils.setField(f, "origin", (short) origin);
        ReflectionTestUtils.setField(f, "category", category);
        ReflectionTestUtils.setField(f, "repName", repName);
        ReflectionTestUtils.setField(f, "servingAmount", new BigDecimal("300"));
        return f;
    }

    private static String raw(String name) {
        return food("R101-1", name, 1, "과일류", null).displayName();
    }

    @Test
    void 원재료는_종류를_앞에_두고_세부와_상태는_괄호() {
        assertThat(raw("바나나_생것")).isEqualTo("바나나 (생것)");        // 음식 규칙이면 「생것바나나」
        assertThat(raw("간장_재래")).isEqualTo("간장 (재래)");            // 음식 규칙이면 「재래간장」
        assertThat(raw("소금_천일염")).isEqualTo("소금 (천일염)");
        assertThat(raw("간장_개량_양조")).isEqualTo("간장 (개량, 양조)");
        assertThat(raw("수제비면_감자_생것_삶은것")).isEqualTo("수제비면 (감자, 생것, 삶은것)");
        assertThat(raw("참기름")).isEqualTo("참기름");                    // 조각 하나는 그대로
    }

    @Test
    void 원재료도_뒤_조각에_종류가_들어_있으면_그게_이름() {
        assertThat(raw("설탕_백설탕")).isEqualTo("백설탕");
        assertThat(raw("배_돌배_생것")).isEqualTo("돌배 (생것)");
    }

    @Test
    void 원재료는_기원이_2여도_프랜차이즈_규칙을_안_탄다() {
        // R2는 기원 2로 옴. 프랜차이즈 규칙(뒤 조각만)이면 「난황액 설탕첨가」로 종류가 빠짐
        Food egg = food("R210-1", "달걀_난황액_설탕첨가", 2, "난류", null);
        assertThat(egg.displayName()).isEqualTo("달걀 (난황액, 설탕첨가)");
    }

    @Test
    void 음식은_예전_규칙_그대로() {
        assertThat(food("D101-1", "볶음밥_김치", 1, "밥류", "볶음밥").displayName()).isEqualTo("김치볶음밥");
        assertThat(food("D220-1", "커피_아메리카노 핫(HOT)", 2, "음료 및 차류", "커피").displayName())
                .isEqualTo("아메리카노 핫(HOT)");
    }

    @Test
    void 원재료는_주식이_아니고_단위는_인분() {
        // 분류 이름이 음식 분류와 겹쳐도(밥류) 원재료면 재료로 봄
        Food rice = food("R101-2", "쌀_백미", 1, "밥류", "밥");
        assertThat(rice.isRawIngredient()).isTrue();
        assertThat(rice.isStaple()).isFalse();
        assertThat(rice.unitLabel()).isEqualTo(Food.DEFAULT_UNIT);

        Food dish = food("D101-2", "쌀밥", 1, "밥류", "밥");
        assertThat(dish.isRawIngredient()).isFalse();
        assertThat(dish.isStaple()).isTrue();
        assertThat(dish.unitLabel()).isEqualTo("공기");
    }
}
