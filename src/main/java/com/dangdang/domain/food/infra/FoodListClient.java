package com.dangdang.domain.food.infra;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

// 식약처 식품영양성분DB 전체 목록을 한 쪽씩 받기 (동기화용). 테스트에서는 가짜로 바꿔 끼움
public interface FoodListClient {

    // page는 1부터. 받은 줄 중 음식(DB_GRP_CM = D)만 rows에 담는다. received는 거르기 전 줄 수
    Page fetchPage(int page, int size);

    record Page(int totalCount, int received, List<Row> rows) {}

    // 모르는 값은 null (0으로 바꾸지 않음, foods와 같은 규칙). 영양값은 기준량(100g·100ml)당
    record Row(String foodCode, String name, String repName, String category, int origin, String maker,
               String baseUnit, BigDecimal servingAmount,
               BigDecimal kcal, BigDecimal carbG, BigDecimal sugarG, BigDecimal proteinG, BigDecimal fatG,
               LocalDate updatedOn) {}
}
