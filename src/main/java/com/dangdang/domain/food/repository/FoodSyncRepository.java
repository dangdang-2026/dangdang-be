package com.dangdang.domain.food.repository;

import com.dangdang.domain.food.infra.FoodListClient.Row;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

// 식약처에서 받은 음식을 foods에 넣거나 고친다. 지우지는 않는다
// (식사 기록 meal_items가 food_code를 들고 있어서, 지우면 「같은 음식 지난 기록」이 끊김)
@Repository
@RequiredArgsConstructor
public class FoodSyncRepository {

    private static final BigDecimal MAX_NUTRIENT = new BigDecimal("99999.99");   // NUMERIC(7,2)
    private static final BigDecimal MAX_SERVING = new BigDecimal("999999.9");    // NUMERIC(7,1)

    private final JdbcTemplate jdbc;

    // 값이 하나라도 다를 때만 고친다 (매주 2만 줄을 다시 쓰지 않게, 고친 수를 셀 수 있게)
    // 식약처가 빈 값으로 보낸 칸은 우리 값을 그대로 둔다 (11-30 비교: 분류가 비어서 오는 줄이 22개 있었음)
    // 기준량(g/ml)도 같다. 빈 값으로 오면 우리 값을 두고, 새로 넣는 줄만 g로 넣는다
    //   EXCLUDED에는 g로 바꾼 값이 들어가서 받은 그대로의 값을 15, 16번에 한 번 더 넣는다
    // 이름이 바뀐 줄은 이름 벡터를 비운다 → FoodEmbeddingFiller가 새 이름으로 다시 채움
    // search_name·rep_norm은 트리거(trg_food_fill_search)가 이름·대표식품명이 바뀔 때 알아서 다시 계산한다 (#244)
    private static final String UPSERT = """
            INSERT INTO foods (food_code, name, rep_name, category, origin, maker, base_unit, serving_amount,
                               kcal, carb_g, sugar_g, protein_g, fat_g, source_version)
            VALUES (?, ?, ?, ?, ?, ?, COALESCE(CAST(? AS VARCHAR), 'g'), ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (food_code) DO UPDATE SET
                name = EXCLUDED.name,
                rep_name = COALESCE(EXCLUDED.rep_name, foods.rep_name),
                category = COALESCE(EXCLUDED.category, foods.category),
                origin = EXCLUDED.origin,
                maker = COALESCE(EXCLUDED.maker, foods.maker),
                base_unit = COALESCE(CAST(? AS VARCHAR), foods.base_unit),
                serving_amount = COALESCE(EXCLUDED.serving_amount, foods.serving_amount),
                kcal = COALESCE(EXCLUDED.kcal, foods.kcal),
                carb_g = COALESCE(EXCLUDED.carb_g, foods.carb_g),
                sugar_g = COALESCE(EXCLUDED.sugar_g, foods.sugar_g),
                protein_g = COALESCE(EXCLUDED.protein_g, foods.protein_g),
                fat_g = COALESCE(EXCLUDED.fat_g, foods.fat_g),
                source_version = EXCLUDED.source_version,
                name_embedding = CASE WHEN foods.name = EXCLUDED.name THEN foods.name_embedding END
            WHERE (foods.name, foods.rep_name, foods.category, foods.origin, foods.maker, foods.base_unit,
                   foods.serving_amount, foods.kcal, foods.carb_g, foods.sugar_g, foods.protein_g, foods.fat_g)
                  IS DISTINCT FROM
                  (EXCLUDED.name, COALESCE(EXCLUDED.rep_name, foods.rep_name),
                   COALESCE(EXCLUDED.category, foods.category), EXCLUDED.origin,
                   COALESCE(EXCLUDED.maker, foods.maker), COALESCE(CAST(? AS VARCHAR), foods.base_unit),
                   COALESCE(EXCLUDED.serving_amount, foods.serving_amount), COALESCE(EXCLUDED.kcal, foods.kcal),
                   COALESCE(EXCLUDED.carb_g, foods.carb_g), COALESCE(EXCLUDED.sugar_g, foods.sugar_g),
                   COALESCE(EXCLUDED.protein_g, foods.protein_g), COALESCE(EXCLUDED.fat_g, foods.fat_g))
            """;

    // 새로 넣었거나 값이 바뀐 줄 수. 날짜가 없는 줄은 fallbackVersion(받은 날)으로
    public int upsert(List<Row> rows, LocalDate fallbackVersion) {
        if (rows.isEmpty()) {
            return 0;
        }
        int[][] counts = jdbc.batchUpdate(UPSERT, rows, 500, (ps, r) -> {
            ps.setString(1, r.foodCode());
            ps.setString(2, cut(r.name(), 100));
            ps.setString(3, cut(r.repName(), 100));
            ps.setString(4, cut(r.category(), 30));
            ps.setShort(5, (short) r.origin());
            ps.setString(6, cut(r.maker(), 100));
            ps.setString(7, r.baseUnit());
            ps.setBigDecimal(8, fit(r.servingAmount(), MAX_SERVING));
            ps.setBigDecimal(9, fit(r.kcal(), MAX_NUTRIENT));
            ps.setBigDecimal(10, fit(r.carbG(), MAX_NUTRIENT));
            ps.setBigDecimal(11, fit(r.sugarG(), MAX_NUTRIENT));
            ps.setBigDecimal(12, fit(r.proteinG(), MAX_NUTRIENT));
            ps.setBigDecimal(13, fit(r.fatG(), MAX_NUTRIENT));
            ps.setDate(14, Date.valueOf(r.updatedOn() != null ? r.updatedOn() : fallbackVersion));
            ps.setString(15, r.baseUnit());
            ps.setString(16, r.baseUnit());
        });
        return Arrays.stream(counts).flatMapToInt(Arrays::stream).map(c -> c > 0 ? 1 : 0).sum();
    }

    private static String cut(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }

    // 칸에 안 들어가는 큰 값은 잘못 들어온 값으로 보고 모름(null)으로
    private static BigDecimal fit(BigDecimal v, BigDecimal max) {
        return v == null || v.compareTo(max) > 0 ? null : v;
    }
}
