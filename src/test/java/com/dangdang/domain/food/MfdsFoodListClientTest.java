package com.dangdang.domain.food;

import com.dangdang.domain.food.infra.FoodListClient;
import com.dangdang.domain.food.infra.MfdsFoodListClient;
import com.dangdang.global.config.property.MfdsProperties;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 식약처 응답 읽기. 응답은 11-30 실제 호출에서 칸만 줄여 옮긴 것
class MfdsFoodListClientTest {

    private final MfdsFoodListClient client = new MfdsFoodListClient(new MfdsProperties("k"), JsonMapper.builder().build());

    private FoodListClient.Page parse(String body) {
        return ReflectionTestUtils.invokeMethod(client, "parse", body);
    }

    @Test
    void 음식만_골라_foods_칸으로_바꾼다() {
        FoodListClient.Page page = parse("""
                {"header":{"resultCode":"00","resultMsg":"NORMAL SERVICE."},
                 "body":{"pageNo":1,"totalCount":347330,"numOfRows":3,"items":[
                  {"FOOD_CD":"D101-004160000-0001","FOOD_NM_KR":"국밥_돼지머리","DB_GRP_CM":"D","FOOD_OR_CD":"1",
                   "FOOD_CAT1_NM":"밥류","FOOD_REF_NM":"국밥","SERVING_SIZE":"100g","Z10500":"900.000g",
                   "AMT_NUM1":"137.000","AMT_NUM3":"6.70","AMT_NUM4":"5.16","AMT_NUM6":"15.94","AMT_NUM7":"0.16",
                   "MAKER_NM":null,"UPDATE_DATE":"2026-10-13"},
                  {"FOOD_CD":"P101-001000100-F001-002","FOOD_NM_KR":"가공식품","DB_GRP_CM":"P","FOOD_OR_CD":"1"},
                  {"FOOD_CD":"D102-1","FOOD_NM_KR":"기원 모름","DB_GRP_CM":"D","FOOD_OR_CD":""}
                 ]}}
                """);

        assertThat(page.totalCount()).isEqualTo(347330);
        assertThat(page.received()).isEqualTo(3);
        assertThat(page.rows()).singleElement().satisfies(r -> {
            assertThat(r.foodCode()).isEqualTo("D101-004160000-0001");
            assertThat(r.repName()).isEqualTo("국밥");
            assertThat(r.category()).isEqualTo("밥류");
            assertThat(r.origin()).isEqualTo(1);
            assertThat(r.maker()).isNull();
            assertThat(r.baseUnit()).isEqualTo("g");
            assertThat(r.servingAmount()).isEqualByComparingTo("900");
            assertThat(r.kcal()).isEqualByComparingTo("137");
            assertThat(r.carbG()).isEqualByComparingTo("15.94");
            assertThat(r.sugarG()).isEqualByComparingTo("0.16");
            assertThat(r.proteinG()).isEqualByComparingTo("6.70");
            assertThat(r.fatG()).isEqualByComparingTo("5.16");
            assertThat(r.updatedOn()).isEqualTo(LocalDate.of(2026, 10, 13));
        });
    }

    @Test
    void 원재료는_전부_받아_이름을_언더스코어로_바꾸고_가공식품은_버린다() {
        // 음식(D) + 원재료 전부(R1·R2). 생것이 아닌 조미료(간장)·상태(삶은것)도 받고, 가공식품(P)만 버림 (#261)
        FoodListClient.Page page = parse("""
                {"header":{"resultCode":"00"},"body":{"totalCount":7,"items":[
                  {"FOOD_CD":"R121-1","FOOD_NM_KR":"바나나, 생것","DB_GRP_CM":"R1","FOOD_OR_CD":"1",
                   "FOOD_CAT1_NM":"과일류","FOOD_REF_NM":"바나나","SERVING_SIZE":"100g","AMT_NUM1":"80.000"},
                  {"FOOD_CD":"R221-1","FOOD_NM_KR":"명태, 알, 생것","DB_GRP_CM":"R2","FOOD_OR_CD":"2",
                   "FOOD_CAT1_NM":"어패류","FOOD_REF_NM":"명태","SERVING_SIZE":"100g"},
                  {"FOOD_CD":"R118-1","FOOD_NM_KR":"간장, 재래","DB_GRP_CM":"R1","FOOD_OR_CD":"1",
                   "FOOD_CAT1_NM":"조미료류","SERVING_SIZE":"100g","AMT_NUM1":"34.00"},
                  {"FOOD_CD":"R102-1","FOOD_NM_KR":"부지깽이, 삶아서 말린것","DB_GRP_CM":"R1","FOOD_OR_CD":"1"},
                  {"FOOD_CD":"R211-1","FOOD_NM_KR":"바지락/데쳐서 말린것","DB_GRP_CM":"R2","FOOD_OR_CD":"2"},
                  {"FOOD_CD":"D117-707000000-0001","FOOD_NM_KR":"test","DB_GRP_CM":"R1","FOOD_OR_CD":"1"},
                  {"FOOD_CD":"P101-1","FOOD_NM_KR":"가공식품","DB_GRP_CM":"P","FOOD_OR_CD":"1"}
                 ]}}
                """);

        // 쉼표·/ → _ (조각 안 띄어쓰기는 둠), 코드가 R이 아닌 원재료 줄(12-07 실제로 있던 "test")과 가공식품은 제외
        assertThat(page.rows()).extracting(FoodListClient.Row::name)
                .containsExactly("바나나_생것", "명태_알_생것", "간장_재래", "부지깽이_삶아서 말린것", "바지락_데쳐서 말린것");
        assertThat(page.rows().getFirst().repName()).isEqualTo("바나나");
        assertThat(page.rows().getFirst().origin()).isEqualTo(1);
    }

    @Test
    void 쉼표_든_숫자와_빈_값과_ml을_읽는다() {
        FoodListClient.Page page = parse("""
                {"header":{"resultCode":"00"},"body":{"totalCount":1,"items":[
                  {"FOOD_CD":"D401-1","FOOD_NM_KR":"우유","DB_GRP_CM":"D","FOOD_OR_CD":"4","SERVING_SIZE":"100ml",
                   "Z10500":"","AMT_NUM1":"1,670.000","AMT_NUM6":"","UPDATE_DATE":""}]}}
                """);

        FoodListClient.Row r = page.rows().getFirst();
        assertThat(r.baseUnit()).isEqualTo("ml");
        assertThat(r.kcal()).isEqualByComparingTo(new BigDecimal("1670"));
        assertThat(r.servingAmount()).isNull();
        assertThat(r.carbG()).isNull();   // 모르는 값은 0이 아니라 null
        assertThat(r.updatedOn()).isNull();
    }

    @Test
    void 기준량이_비어_있으면_g로_정하지_않고_모름으로() {
        FoodListClient.Page page = parse("""
                {"header":{"resultCode":"00"},"body":{"totalCount":1,"items":[
                  {"FOOD_CD":"D401-2","FOOD_NM_KR":"두유","DB_GRP_CM":"D","FOOD_OR_CD":"4","SERVING_SIZE":""}]}}
                """);

        assertThat(page.rows().getFirst().baseUnit()).isNull();
    }

    @Test
    void 키_오류나_최대_줄_수_초과는_실패로() {
        assertThatThrownBy(() -> parse("""
                {"OpenAPI_ServiceResponse":{"cmmMsgHeader":{"errMsg":"SERVICE_KEY_IS_NOT_REGISTERED_ERROR","returnReasonCode":"30"}}}
                """)).hasMessageContaining("SERVICE_KEY_IS_NOT_REGISTERED_ERROR");
        assertThatThrownBy(() -> parse("""
                {"header":{"resultCode":"11","resultMsg":"numOfRows maximum is =[500]"},"body":{}}
                """)).hasMessageContaining("resultCode=11");
    }
}
