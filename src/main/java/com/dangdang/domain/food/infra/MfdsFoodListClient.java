package com.dangdang.domain.food.infra;

import com.dangdang.global.config.property.MfdsProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

// 식약처 식품영양성분DB정보 (공공데이터포털 15127578) > 식품 영양성분 조회
// 응답 칸은 11-30 실제 호출로 확인 (가래떡 D102-053000000-0001이 foods와 값이 같음)
//  - 음식·가공식품·원재료가 한 목록에 섞여 34만 줄. 음식은 DB_GRP_CM = "D"
//  - 숫자는 글자로 오고 쉼표가 들어감 ("1,670.000"), 빈 값은 ""
//  - 한 쪽 최대 500줄 (넘으면 resultCode 11)
@Slf4j
@Component
public class MfdsFoodListClient implements FoodListClient {

    private static final String URL =
            "https://apis.data.go.kr/1471000/FoodNtrCpntDbInfo03/getFoodNtrCpntDbInq03";

    private final MfdsProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public MfdsFoodListClient(MfdsProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3_000);
        factory.setReadTimeout(60_000);   // 500줄 한 쪽에 3초쯤 (11-30 실측). 공공 API라 넉넉히
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    @Override
    public Page fetchPage(int page, int size) {
        if (!properties.hasServiceKey()) {
            throw new IllegalStateException("MFDS_SERVICE_KEY가 비어 있음");
        }
        // 값은 {변수}로 넣어야 키가 제대로 인코딩됨 (HiraHospitalSearchClient와 같음)
        String body = restClient.get()
                .uri(URL + "?serviceKey={key}&pageNo={page}&numOfRows={size}&type=json",
                        Map.of("key", properties.serviceKey(), "page", page, "size", size))
                .retrieve()
                .body(String.class);
        return parse(body);
    }

    // 키 오류는 200 + {"OpenAPI_ServiceResponse": ...} 로 와서 header가 없다 → resultCode ""로 실패
    Page parse(String body) {
        JsonNode root = objectMapper.readTree(body);
        String resultCode = root.path("header").path("resultCode").asString("");
        if (!"00".equals(resultCode)) {
            String msg = root.path("header").path("resultMsg").asString(
                    root.path("OpenAPI_ServiceResponse").path("cmmMsgHeader").path("errMsg").asString(""));
            throw new IllegalStateException("식약처 정상 응답 아님 resultCode=" + resultCode + " " + msg);
        }
        JsonNode items = root.path("body").path("items");
        List<Row> rows = new ArrayList<>();
        int received = 0;
        for (JsonNode it : items) {
            received++;
            if (!keep(it)) {
                continue;
            }
            Row row = toRow(it);
            if (row != null) {
                rows.add(row);
            }
        }
        return new Page(root.path("body").path("totalCount").asInt(0), received, rows);
    }

    // 받을 행: 음식(DB_GRP_CM="D") + 원재료 중 "생것"(R1·R2). 가공식품(P)·가공된 원재료는 버림 (#252)
    //  - 생과일·생채소·생수산물 등 날것만 받아 "생바나나"도 검색되게 함 (가공식품은 양이 수십만이라 제외)
    private static boolean keep(JsonNode it) {
        String grp = text(it, "DB_GRP_CM");
        if ("D".equals(grp)) {
            return true;
        }
        String name = text(it, "FOOD_NM_KR");
        return ("R1".equals(grp) || "R2".equals(grp)) && name != null && name.contains("생것");
    }

    // 코드·이름이 없거나 기원이 1~7이 아니면 null (foods 제약에 걸리니 버림)
    // 11-30 기준 기원 8(카페 프랜차이즈 신메뉴 등) 64개가 있다. 8을 받으려면 foods.origin 제약과 검색 순서부터 정해야 해서 지금은 뺀다
    private static Row toRow(JsonNode it) {
        String code = text(it, "FOOD_CD");
        String name = rawName(text(it, "FOOD_NM_KR"), text(it, "DB_GRP_CM"));
        Integer origin = origin(text(it, "FOOD_OR_CD"));
        if (code == null || name == null || origin == null) {
            return null;
        }
        return new Row(code, name, text(it, "FOOD_REF_NM"), text(it, "FOOD_CAT1_NM"), origin, text(it, "MAKER_NM"),
                baseUnit(text(it, "SERVING_SIZE")), number(text(it, "Z10500")),
                number(text(it, "AMT_NUM1")),    // 에너지 kcal
                number(text(it, "AMT_NUM6")),    // 탄수화물 g
                number(text(it, "AMT_NUM7")),    // 당류 g
                number(text(it, "AMT_NUM3")),    // 단백질 g
                number(text(it, "AMT_NUM4")),    // 지방 g
                date(text(it, "UPDATE_DATE")));
    }

    private static String text(JsonNode it, String key) {
        JsonNode v = it.get(key);
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.asString().strip();
        return s.isEmpty() || s.equals("-") ? null : s;
    }

    // 원재료(R1·R2) 이름은 "배, 돌배, 생것"처럼 쉼표로 와서 우리 "_" 체계(종류_재료)로 바꾼다. 음식(D)은 그대로
    // 이렇게 하면 displayName·search_name·단위 로직이 음식과 똑같이 돌고, "생것"이 맨 끝 조각이 돼 랭킹 보정에 쓰임 (#252)
    private static String rawName(String name, String grp) {
        if (name == null || !("R1".equals(grp) || "R2".equals(grp))) {
            return name;
        }
        return name.replace(", ", "_").replace(",", "_").replace(" ", "");
    }

    private static Integer origin(String v) {
        if (v == null || !v.matches("[1-7]")) {
            return null;
        }
        return Integer.parseInt(v);
    }

    // "100g" → g, "100ml" → ml. 비어 있으면 모름(null) → 이미 있는 줄은 우리 값 유지
    private static String baseUnit(String v) {
        if (v == null) {
            return null;
        }
        return v.toLowerCase().endsWith("ml") ? "ml" : "g";
    }

    // "1,670.000" "900.000g" → 숫자. 숫자가 아니면 null
    static BigDecimal number(String v) {
        if (v == null) {
            return null;
        }
        String digits = v.replace(",", "").replaceAll("[^0-9.]", "");
        try {
            return digits.isEmpty() ? null : new BigDecimal(digits);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LocalDate date(String v) {
        try {
            return v == null ? null : LocalDate.parse(v);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
