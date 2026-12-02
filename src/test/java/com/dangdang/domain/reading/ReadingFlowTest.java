package com.dangdang.domain.reading;

import com.dangdang.domain.user.entity.User;
import com.dangdang.domain.user.repository.UserRepository;
import com.dangdang.global.config.ClockConfig;
import com.jayway.jsonpath.JsonPath;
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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.dangdang.support.TestConsents.grantSensitive;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ReadingFlowTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    Cookie access;   // 지수(주인공)
    Cookie other;    // 남의 기록 확인용 다른 사용자

    @BeforeEach
    void loginFirst() throws Exception {
        access = signupAndLogin("jisu@x.com");
        other = signupAndLogin("minho@x.com");
    }

    @AfterEach
    void clean() { // users를 지우면 readings·criteria_versions도 같이 지워짐 (ON DELETE CASCADE)
        jdbc.update("DELETE FROM users");
        redis.getConnectionFactory().getConnection().serverCommands().flushDb();
    }

    private Cookie signupAndLogin(String email) throws Exception {
        grantSensitive(jdbc,
                userRepository.save(User.ofEmail(email, "테스트", passwordEncoder.encode("abcd1234"), Instant.now())));
        return mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"abcd1234\"}"))
                .andReturn().getResponse().getCookie("ACCESS_TOKEN");
    }

    // 등록하고 readingId 돌려줌 (201 기대)
    private long create(int value, Instant measuredAt) throws Exception {
        String body = mvc.perform(post("/api/readings").cookie(access)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(readingJson(value, measuredAt, "FASTING")))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.readingId")).longValue();
    }

    private static String readingJson(int value, Instant measuredAt, String type) {
        return "{\"value\":" + value + ",\"measuredAt\":\"" + measuredAt + "\",\"readingType\":\"" + type + "\"}";
    }

    // 한국 날짜 그날의 hh:mm 시각
    private static Instant kst(LocalDate date, int hour, int minute) {
        return date.atTime(hour, minute).atZone(ClockConfig.KST).toInstant();
    }

    private static LocalDate today() {
        return LocalDate.now(ClockConfig.KST);
    }

    // ---------- 등록 ----------

    @Test
    void 방금_잰_값을_등록하면_201이고_늦게_적음이_아니다() throws Exception {
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content(readingJson(95, Instant.now(), "FASTING")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.value").value(95))
                .andExpect(jsonPath("$.data.criteriaVersionId").exists())   // 기준이 없어도 빈 기준이 붙음
                .andExpect(jsonPath("$.data.enteredLate").value(false));
    }

    @Test
    void 삼십분_넘게_지나서_적으면_늦게_적음() throws Exception {
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content(readingJson(140, Instant.now().minus(Duration.ofMinutes(31)), "POST_MEAL")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.enteredLate").value(true));
    }

    // ---------- 등록 멱등키 (#230) ----------

    // clientRequestId를 붙여 등록. 저장된(또는 되돌려받은) readingId를 돌려줌 (201 기대)
    private long createWithKey(int value, Instant measuredAt, String clientRequestId) throws Exception {
        String body = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":" + value + ",\"measuredAt\":\"" + measuredAt
                                + "\",\"readingType\":\"FASTING\",\"clientRequestId\":\"" + clientRequestId + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.readingId")).longValue();
    }

    @Test
    void 같은_등록번호로_다시_보내면_중복_없이_처음_기록을_돌려준다() throws Exception {
        Instant at = Instant.now();
        long firstId = createWithKey(95, at, "dev-1");

        // 같은 번호로 재시도 — 값이 달라도 새로 만들지 않고 처음 저장한 기록을 그대로 돌려줌
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":180,\"measuredAt\":\"" + at
                                + "\",\"readingType\":\"FASTING\",\"clientRequestId\":\"dev-1\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.readingId").value((int) firstId))
                .andExpect(jsonPath("$.data.value").value(95));   // 처음 값 그대로 (재시도 본문은 무시)

        assertThat(jdbc.queryForObject("SELECT count(*) FROM readings", Integer.class)).isEqualTo(1);
    }

    @Test
    void 다른_등록번호면_각각_새로_저장된다() throws Exception {
        Instant at = Instant.now();
        long a = createWithKey(92, at, "dev-A");
        long b = createWithKey(130, at, "dev-B");
        assertThat(a).isNotEqualTo(b);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM readings", Integer.class)).isEqualTo(2);
    }

    @Test
    void 등록번호가_없으면_매번_새로_저장된다() throws Exception {
        Instant at = Instant.now();
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content(readingJson(90, at, "FASTING"))).andExpect(status().isCreated());
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content(readingJson(90, at, "FASTING"))).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM readings", Integer.class)).isEqualTo(2);
    }

    @Test
    void 지운_뒤_같은_등록번호로_다시_보내면_새로_저장된다() throws Exception {
        Instant at = Instant.now();
        long firstId = createWithKey(95, at, "dev-1");
        mvc.perform(delete("/api/readings/" + firstId).cookie(access)).andExpect(status().isOk());

        long secondId = createWithKey(100, at, "dev-1");   // 살아 있는 기록이 없어 새로 저장
        assertThat(secondId).isNotEqualTo(firstId);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM readings WHERE deleted_at IS NULL",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void 지운_뒤_같은_등록번호로_재등록한_상태에서_처음_기록을_되돌리면_409() throws Exception {
        Instant at = Instant.now();
        long firstId = createWithKey(95, at, "dev-1");
        mvc.perform(delete("/api/readings/" + firstId).cookie(access)).andExpect(status().isOk());
        createWithKey(100, at, "dev-1");   // 같은 번호로 새 기록을 저장해 둠 (살아 있음)

        // 처음 기록을 되돌리면 (user_id, dev-1) 살아 있는 줄이 둘이 돼 uq_readings_client_request에 걸림 → 500 아니라 409
        mvc.perform(post("/api/readings/" + firstId + "/restore").cookie(access))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("READING_40905"));

        // 걸린 트랜잭션은 롤백 — 지운 기록은 지운 채, 새 기록만 살아 있음 (데이터 안 깨짐)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM readings WHERE deleted_at IS NULL",
                Integer.class)).isEqualTo(1);
    }

    @Test
    void 범위_밖이거나_미래_시각이면_400() throws Exception {
        for (String body : List.of(
                readingJson(19, Instant.now(), "FASTING"),
                readingJson(601, Instant.now(), "FASTING"),
                readingJson(100, Instant.now().plus(Duration.ofDays(1)), "FASTING"))) {
            mvc.perform(post("/api/readings").cookie(access)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        }
    }

    // ---------- 상세 ----------

    @Test
    void 남의_기록이나_없는_기록은_404() throws Exception {
        long id = create(95, Instant.now());
        mvc.perform(get("/api/readings/" + id).cookie(other))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("READING_40401"));
        mvc.perform(get("/api/readings/" + (id + 999)).cookie(access))
                .andExpect(status().isNotFound());
    }

    // ---------- 목록 ----------

    @Test
    void 목록은_적은_순서가_아니라_잰_시각_최신순() throws Exception {
        LocalDate day = today().minusDays(1);
        long morning = create(90, kst(day, 8, 0));
        long night = create(120, kst(day, 21, 0));
        long lunch = create(150, kst(day, 13, 0));   // 늦게 적어서 id는 제일 크지만 시각은 중간

        mvc.perform(get("/api/readings").cookie(access)
                        .param("from", day.toString()).param("to", day.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(3))
                .andExpect(jsonPath("$.data.items[0].readingId").value(night))
                .andExpect(jsonPath("$.data.items[1].readingId").value(lunch))
                .andExpect(jsonPath("$.data.items[2].readingId").value(morning))
                .andExpect(jsonPath("$.data.hasNext").value(false))
                .andExpect(jsonPath("$.data.nextCursorAt").doesNotExist());
    }

    @Test
    void 커서로_끝까지_넘기면_빠짐도_겹침도_없다() throws Exception {
        LocalDate day = today().minusDays(1);
        Instant sameTime = kst(day, 12, 0);
        List<Long> created = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            created.add(create(100 + i, sameTime));   // 잰 시각이 전부 같아도 id로 순서가 정해져야 함
        }

        List<Long> seen = new ArrayList<>();
        String cursorAt = null;
        String cursorId = null;
        boolean hasNext = true;
        while (hasNext) {
            var req = get("/api/readings").cookie(access)
                    .param("from", day.toString()).param("to", day.toString()).param("size", "2");
            if (cursorAt != null) req.param("cursorAt", cursorAt).param("cursorId", cursorId);
            String body = mvc.perform(req).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();

            List<Number> ids = JsonPath.read(body, "$.data.items[*].readingId");
            ids.forEach(n -> seen.add(n.longValue()));
            hasNext = JsonPath.read(body, "$.data.hasNext");
            if (hasNext) {
                cursorAt = JsonPath.read(body, "$.data.nextCursorAt");
                cursorId = String.valueOf((Number) JsonPath.read(body, "$.data.nextCursorId"));
            }
        }

        assertThat(seen).containsExactlyElementsOf(created.reversed());   // 같은 시각이면 id 큰 것부터
    }

    @Test
    void 기간은_한국_날짜_기준으로_자른다() throws Exception {
        LocalDate day = today().minusDays(2);
        long lastMinute = create(100, kst(day, 23, 59));
        create(110, kst(day.plusDays(1), 0, 0));   // 다음 날 0시는 빠져야 함 (UTC로는 같은 날 15시)

        mvc.perform(get("/api/readings").cookie(access)
                        .param("from", day.toString()).param("to", day.toString()))
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].readingId").value(lastMinute));
    }

    @Test
    void 남의_기록은_목록에_안_나온다() throws Exception {
        create(95, Instant.now());
        mvc.perform(get("/api/readings").cookie(other)
                        .param("from", today().toString()).param("to", today().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    @Test
    void 기간이_뒤집히거나_커서를_하나만_보내면_400() throws Exception {
        mvc.perform(get("/api/readings").cookie(access)
                        .param("from", today().toString()).param("to", today().minusDays(1).toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("READING_40001"));
        mvc.perform(get("/api/readings").cookie(access)
                        .param("from", today().toString()).param("to", today().toString())
                        .param("cursorId", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("READING_40002"));
    }

    // ---------- 수정 ----------

    @Test
    void 보낸_칸만_바뀌고_나머지는_그대로() throws Exception {
        Instant measuredAt = Instant.now();
        long id = create(95, measuredAt);
        mvc.perform(patch("/api/readings/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":110}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(110))
                .andExpect(jsonPath("$.data.readingType").value("FASTING"))
                .andExpect(jsonPath("$.data.enteredLate").value(false));
    }

    @Test
    void 잰_시각을_앞당기면_늦게_적음이_다시_계산된다() throws Exception {
        long id = create(95, Instant.now());
        mvc.perform(patch("/api/readings/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"measuredAt\":\"" + Instant.now().minus(Duration.ofHours(3)) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enteredLate").value(true));
    }

    @Test
    void 바꿀_값이_없거나_미래_시각이면_400() throws Exception {
        long id = create(95, Instant.now());
        mvc.perform(patch("/api/readings/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("READING_40003"));
        mvc.perform(patch("/api/readings/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"measuredAt\":\"" + Instant.now().plus(Duration.ofDays(1)) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
    }

    @Test
    void 남의_기록은_수정할_수_없다() throws Exception {
        long id = create(95, Instant.now());
        mvc.perform(patch("/api/readings/" + id).cookie(other)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":110}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/readings/" + id).cookie(access))
                .andExpect(jsonPath("$.data.value").value(95));
    }

    // ---------- 삭제 ----------

    @Test
    void 삭제하면_상세_목록에서_사라지고_DB에는_남는다() throws Exception {
        long id = create(95, Instant.now());
        mvc.perform(delete("/api/readings/" + id).cookie(access))
                .andExpect(status().isOk());

        mvc.perform(get("/api/readings/" + id).cookie(access))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/readings").cookie(access)
                        .param("from", today().toString()).param("to", today().toString()))
                .andExpect(jsonPath("$.data.items.length()").value(0));
        Integer rows = jdbc.queryForObject(
                "SELECT count(*) FROM readings WHERE id = ? AND deleted_at IS NOT NULL", Integer.class, id);
        assertThat(rows).isEqualTo(1);   // soft delete: 줄은 남고 deleted_at만 채워짐
    }

    @Test
    void 이미_지운_기록이나_남의_기록은_삭제_404() throws Exception {
        long id = create(95, Instant.now());
        mvc.perform(delete("/api/readings/" + id).cookie(other))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/readings/" + id).cookie(access))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/readings/" + id).cookie(access))
                .andExpect(status().isNotFound());
    }

    // ---------- 식사 연결 (mealId) ----------

    // 식사 하나 등록하고 mealId 돌려줌
    private long createMeal(Cookie who) throws Exception {
        String body = mvc.perform(post("/api/meals").cookie(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealSlot\":\"LUNCH\",\"startedAt\":\"" + Instant.now().minus(Duration.ofHours(2)) + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.mealId")).longValue();
    }

    private static String postMealJson(long mealId) {
        return "{\"value\":150,\"measuredAt\":\"" + Instant.now() + "\",\"readingType\":\"POST_MEAL\",\"mealId\":" + mealId + "}";
    }

    @Test
    void 내_식사를_mealId로_붙여서_등록할_수_있다() throws Exception {
        long mealId = createMeal(access);
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content(postMealJson(mealId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.mealId").value(mealId));
    }

    @Test
    void 남의_식사나_지운_식사나_없는_식사를_붙이면_404() throws Exception {
        long othersMeal = createMeal(other);
        long deletedMeal = createMeal(access);
        mvc.perform(delete("/api/meals/" + deletedMeal).cookie(access)).andExpect(status().isOk());

        for (long mealId : List.of(othersMeal, deletedMeal, deletedMeal + 999)) {
            mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                            .content(postMealJson(mealId)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode").value("MEAL_40401"));
        }
    }

    @Test
    void 수정으로_mealId를_붙이거나_바꿀_수_있다() throws Exception {
        long id = create(150, Instant.now());
        long mealId = createMeal(access);
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealId\":" + mealId + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mealId").value(mealId))
                .andExpect(jsonPath("$.data.value").value(150));   // 다른 칸은 그대로

        long othersMeal = createMeal(other);
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealId\":" + othersMeal + "}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("MEAL_40401"));
    }

    // ---------- 처음 값·고친 시각·식사 연결 끊기 ----------

    @Test
    void 식후를_공복으로_바꾸면_식사_연결이_끊긴다() throws Exception {
        long mealId = createMeal(access);
        String body = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content(postMealJson(mealId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.data.readingId")).longValue();

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"readingType\":\"FASTING\",\"slot\":\"FASTING\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.readingType").value("FASTING"))
                .andExpect(jsonPath("$.data.mealId").value((Object) null))
                .andExpect(jsonPath("$.data.editedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.originalValue").value((Object) null));   // 값은 안 고침
    }

    @Test
    void 같은_값으로_저장하면_수정으로_안_센다() throws Exception {
        long id = create(95, Instant.now());
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":95}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.editedAt").value((Object) null))
                .andExpect(jsonPath("$.data.originalValue").value((Object) null));
    }

    // ---------- 다른 기기에서 먼저 고친 기록 (#172) ----------

    @Test
    void 화면을_연_뒤_다른_기기에서_먼저_고쳤으면_409이고_덮어쓰지_않는다() throws Exception {
        long id = create(95, Instant.now());
        jdbc.update("UPDATE readings SET updated_at = '2026-01-01T00:00:00Z' WHERE id = ?", id);   // 두 수정 사이 시각 차이를 분명하게
        String seenByA = JsonPath.read(mvc.perform(get("/api/readings/" + id).cookie(access))
                .andReturn().getResponse().getContentAsString(), "$.data.updatedAt");

        // 기기 B가 먼저 고침 (expectedUpdatedAt 없이 → 지금처럼 됨)
        String afterB = JsonPath.read(mvc.perform(patch("/api/readings/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":120}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.data.updatedAt");

        // 기기 A가 옛 화면 값으로 고치면 409, 값은 B가 고친 그대로
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":80,\"expectedUpdatedAt\":\"" + seenByA + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("READING_40903"));
        mvc.perform(get("/api/readings/" + id).cookie(access))
                .andExpect(jsonPath("$.data.value").value(120));

        // 새로 받은 값(B의 수정 응답)으로 보내면 됨 → 수정 응답의 updatedAt을 다음 수정에 그대로 쓸 수 있음
        String afterA = JsonPath.read(mvc.perform(patch("/api/readings/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":80,\"expectedUpdatedAt\":\"" + afterB + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(80))
                .andReturn().getResponse().getContentAsString(), "$.data.updatedAt");
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":85,\"expectedUpdatedAt\":\"" + afterA + "\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void expectedUpdatedAt만_보내면_바꿀_값이_없어서_400() throws Exception {
        long id = create(95, Instant.now());
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expectedUpdatedAt\":\"" + Instant.now() + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("READING_40003"));
    }

    // ---------- HI·LO (G-11) ----------

    @Test
    void HI를_보내면_600으로_저장되고_HI가_남는다() throws Exception {
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"meterLimit\":\"HI\",\"measuredAt\":\"" + Instant.now() + "\",\"readingType\":\"OTHER\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.value").value(600))
                .andExpect(jsonPath("$.data.meterLimit").value("HI"))
                .andExpect(jsonPath("$.data.belowLow").value(false));
    }

    @Test
    void 숫자와_HI를_같이_보내거나_둘_다_없으면_400() throws Exception {
        for (String body : List.of(
                "{\"value\":120,\"meterLimit\":\"HI\",\"measuredAt\":\"" + Instant.now() + "\",\"readingType\":\"OTHER\"}",
                "{\"measuredAt\":\"" + Instant.now() + "\",\"readingType\":\"OTHER\"}")) {
            mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("READING_40004"));
        }
    }

    @Test
    void LO를_숫자로_고치면_LO가_풀리고_처음_값이_남는다() throws Exception {
        String body = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"meterLimit\":\"LO\",\"measuredAt\":\"" + Instant.now() + "\",\"readingType\":\"FASTING\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.value").value(20))
                .andExpect(jsonPath("$.data.belowLow").value(true))
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.data.readingId")).longValue();

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":45}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(45))
                .andExpect(jsonPath("$.data.meterLimit").value((Object) null))
                .andExpect(jsonPath("$.data.originalValue").value(20))
                .andExpect(jsonPath("$.data.belowLow").value(true));
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":45,\"meterLimit\":\"LO\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("READING_40004"));
    }

    @Test
    void 숫자_600을_HI로_고치면_값은_같아도_고친_것으로_센다() throws Exception {
        long id = create(600, Instant.now());
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"meterLimit\":\"HI\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(600))
                .andExpect(jsonPath("$.data.meterLimit").value("HI"))
                .andExpect(jsonPath("$.data.originalValue").value(600))
                .andExpect(jsonPath("$.data.editedAt").isNotEmpty());
    }

    @Test
    void HI를_숫자로_고치면_처음_값에_HI가_남는다() throws Exception {
        String body = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"meterLimit\":\"HI\",\"measuredAt\":\"" + Instant.now() + "\",\"readingType\":\"OTHER\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.originalMeterLimit").value((Object) null))
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.data.readingId")).longValue();

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":450}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(450))
                .andExpect(jsonPath("$.data.originalValue").value(600))
                .andExpect(jsonPath("$.data.originalMeterLimit").value("HI"));   // 「처음 600」이 아니라 「처음 HI」
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":600}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.originalValue").value(600))   // 숫자 600은 처음(HI)과 다름
                .andExpect(jsonPath("$.data.originalMeterLimit").value("HI"));
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"meterLimit\":\"HI\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.originalValue").value((Object) null))   // 처음 그대로 HI로 돌아옴
                .andExpect(jsonPath("$.data.originalMeterLimit").value((Object) null));
    }

    @Test
    void 처음_값으로_되돌리면_처음_값은_비고_고친_시각은_남는다() throws Exception {
        long id = create(100, Instant.now());
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":120}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.originalValue").value(100));
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":100}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(100))
                .andExpect(jsonPath("$.data.originalValue").value((Object) null))
                .andExpect(jsonPath("$.data.originalMeterLimit").value((Object) null))
                .andExpect(jsonPath("$.data.editedAt").isNotEmpty());
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":130}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.originalValue").value(100));   // 다시 고치면 처음 값이 다시 남음
    }

    // ---------- 식후 시각 (G-10) ----------

    @Test
    void 식후_혈당을_식사_시작보다_앞_시각으로_적거나_고치면_400() throws Exception {
        long mealId = createMeal(access);   // 2시간 전 시작
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":150,\"measuredAt\":\"" + Instant.now().minus(Duration.ofHours(3))
                                + "\",\"readingType\":\"POST_MEAL\",\"mealId\":" + mealId + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("READING_40005"));

        String body = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content(postMealJson(mealId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.data.readingId")).longValue();
        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"measuredAt\":\"" + Instant.now().minus(Duration.ofHours(3)) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("READING_40005"));
        mvc.perform(get("/api/readings/" + id).cookie(access))
                .andExpect(jsonPath("$.data.editedAt").value((Object) null));   // 400이면 고친 것도 안 남음
    }

    @Test
    void 식사_시작을_혈당보다_뒤로_옮겨_둬도_값만_고치면_200() throws Exception {
        long mealId = createMeal(access);   // 2시간 전 시작
        String body = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":150,\"measuredAt\":\"" + Instant.now().minus(Duration.ofHours(1))
                                + "\",\"readingType\":\"POST_MEAL\",\"mealId\":" + mealId + "}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.data.readingId")).longValue();
        // 식사 시작이 혈당(1시간 전)보다 뒤인 예전 데이터 (지금은 식사 수정이 MEAL_40008로 막아서 DB로 만듦)
        jdbc.update("UPDATE meals SET started_at = ? WHERE id = ?",
                java.sql.Timestamp.from(Instant.now().minus(Duration.ofMinutes(30))), mealId);

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":160}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value(160));
    }

    @Test
    void 식사_시작과_같은_시각은_식후로_적을_수_있다() throws Exception {
        Instant startedAt = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.SECONDS);
        String meal = mvc.perform(post("/api/meals").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealSlot\":\"LUNCH\",\"startedAt\":\"" + startedAt + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long mealId = ((Number) JsonPath.read(meal, "$.data.mealId")).longValue();

        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":150,\"measuredAt\":\"" + startedAt
                                + "\",\"readingType\":\"POST_MEAL\",\"mealId\":" + mealId + "}"))
                .andExpect(status().isCreated());
    }

    @Test
    void 공복_혈당은_식사보다_앞이어도_된다() throws Exception {
        long mealId = createMeal(access);
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":90,\"measuredAt\":\"" + Instant.now().minus(Duration.ofHours(3))
                                + "\",\"readingType\":\"FASTING\",\"mealId\":" + mealId + "}"))
                .andExpect(status().isCreated());
    }

    // ---------- 식후 알림 끝 처리 ----------

    // 병원 기준(식후 60분, 점심 식후만) 넣고, 지금 점심 시작 → 1시간 뒤 알림이 예약된 식사 id
    private long lunchWithReminder() throws Exception {
        mvc.perform(post("/api/criteria-versions").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"postMealMinutes\":60,\"measureSlots\":[\"LUNCH_AFTER\"]}"))
                .andExpect(status().isCreated());
        String body = mvc.perform(post("/api/meals").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealSlot\":\"LUNCH\",\"startedAt\":\"" + Instant.now() + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.mealId")).longValue();
    }

    private Map<String, Object> reminderOf(long mealId) {
        return jdbc.queryForMap("SELECT status, reading_id FROM reminders WHERE meal_id = ?", mealId);
    }

    @Test
    void 알림_전에_식후_혈당을_적으면_알림이_DONE이_되고_혈당이_붙는다() throws Exception {
        long mealId = lunchWithReminder();
        assertThat(reminderOf(mealId).get("status")).isEqualTo("SCHEDULED");

        String body = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content(postMealJson(mealId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long readingId = ((Number) JsonPath.read(body, "$.data.readingId")).longValue();

        Map<String, Object> reminder = reminderOf(mealId);
        assertThat(reminder.get("status")).isEqualTo("DONE");
        assertThat(((Number) reminder.get("reading_id")).longValue()).isEqualTo(readingId);
    }

    @Test
    void 알림을_받은_뒤에_적어도_DONE이_된다() throws Exception {
        long mealId = lunchWithReminder();
        jdbc.update("UPDATE reminders SET status = 'SENT' WHERE meal_id = ?", mealId);   // 이미 보냈다고 침

        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content(postMealJson(mealId)))
                .andExpect(status().isCreated());

        assertThat(reminderOf(mealId).get("status")).isEqualTo("DONE");
    }

    @Test
    void 수정으로_식사를_붙여도_알림이_DONE이_된다() throws Exception {
        long mealId = lunchWithReminder();
        long id = create(150, Instant.now());   // 식사 없이 먼저 적음

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealId\":" + mealId + "}"))
                .andExpect(status().isOk());

        Map<String, Object> reminder = reminderOf(mealId);
        assertThat(reminder.get("status")).isEqualTo("DONE");
        assertThat(((Number) reminder.get("reading_id")).longValue()).isEqualTo(id);
    }

    @Test
    void 공복으로_적은_혈당을_식후로_바꾸면_공복_알림_시각으로_재야_할_시각을_구하지_않는다() throws Exception {
        LocalDate day = today().minusDays(1);
        mvc.perform(post("/api/criteria-versions").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"postMealMinutes\":60,\"measureSlots\":[\"FASTING\",\"BREAKFAST_AFTER\"],"
                                + "\"effectiveFrom\":\"" + day.minusDays(10) + "\"}"))
                .andExpect(status().isCreated());
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'jisu@x.com'", Long.class);
        jdbc.update("INSERT INTO reminders (user_id, slot, scheduled_at, status, sent_at) VALUES (?, 'FASTING', ?, 'SENT', ?)",
                userId, java.sql.Timestamp.from(kst(day, 7, 30)), java.sql.Timestamp.from(kst(day, 7, 30)));
        String created = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":150,\"measuredAt\":\"" + kst(day, 8, 0)
                                + "\",\"readingType\":\"FASTING\",\"slot\":\"FASTING\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(created, "$.data.readingId")).longValue();
        assertThat(jdbc.queryForObject("SELECT status FROM reminders WHERE slot = 'FASTING'", String.class))
                .isEqualTo("DONE");   // 공복 알림을 이 혈당이 끝냄
        String meal = mvc.perform(post("/api/meals").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealSlot\":\"BREAKFAST\",\"startedAt\":\"" + kst(day, 6, 0) + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long breakfast = ((Number) JsonPath.read(meal, "$.data.mealId")).longValue();

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"readingType\":\"POST_MEAL\",\"slot\":\"BREAKFAST_AFTER\",\"mealId\":" + breakfast + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.expectedAt").value(kst(day, 7, 0).toString()))   // 아침 6시 + 60분 (공복 알림 7:30 아님)
                .andExpect(jsonPath("$.data.timing").value("LATE"));

        Map<String, Object> fasting = jdbc.queryForMap("SELECT status, reading_id FROM reminders WHERE slot = 'FASTING'");
        assertThat(fasting.get("status")).isEqualTo("SENT");   // 보낸 알림이라 다시 "놓친 측정"으로 셈
        assertThat(fasting.get("reading_id")).isNull();
    }

    @Test
    void 점심_혈당을_저녁_식사로_옮기면_점심_알림은_풀리고_저녁_알림이_끝난다() throws Exception {
        mvc.perform(post("/api/criteria-versions").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"postMealMinutes\":60,\"measureSlots\":[\"LUNCH_AFTER\",\"DINNER_AFTER\"]}"))
                .andExpect(status().isCreated());
        long lunch = mealStartedNow("LUNCH");
        long dinner = mealStartedNow("DINNER");
        jdbc.update("UPDATE reminders SET status = 'SENT', sent_at = now() WHERE meal_id = ?", lunch);   // 점심 알림은 이미 보냄
        String body = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content(postMealJson(lunch)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = ((Number) JsonPath.read(body, "$.data.readingId")).longValue();
        assertThat(reminderOf(lunch).get("status")).isEqualTo("DONE");

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealId\":" + dinner + "}"))
                .andExpect(status().isOk());

        Map<String, Object> lunchReminder = reminderOf(lunch);
        assertThat(lunchReminder.get("status")).isEqualTo("SENT");   // 점심은 다시 "놓친 측정"
        assertThat(lunchReminder.get("reading_id")).isNull();
        Map<String, Object> dinnerReminder = reminderOf(dinner);
        assertThat(dinnerReminder.get("status")).isEqualTo("DONE");
        assertThat(((Number) dinnerReminder.get("reading_id")).longValue()).isEqualTo(id);
    }

    // 식후 혈당 하나 등록하고 readingId 돌려줌
    private long createPostMeal(long mealId) throws Exception {
        String body = mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content(postMealJson(mealId)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.readingId")).longValue();
    }

    @Test
    void 지운_식사의_알림은_혈당을_공복으로_고쳐도_되살아나지_않는다() throws Exception {
        long mealId = lunchWithReminder();
        long id = createPostMeal(mealId);
        assertThat(reminderOf(mealId).get("status")).isEqualTo("DONE");
        mvc.perform(delete("/api/meals/" + mealId).cookie(access)).andExpect(status().isOk());

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"readingType\":\"FASTING\",\"slot\":\"FASTING\"}"))
                .andExpect(status().isOk());

        Map<String, Object> reminder = reminderOf(mealId);
        assertThat(reminder.get("status")).isEqualTo("CANCELED");   // SCHEDULED로 돌아가 "재세요"가 가면 안 됨
        assertThat(reminder.get("reading_id")).isNull();
    }

    @Test
    void 알림을_들고_있던_혈당을_다른_식사로_옮기면_남은_식후_혈당이_알림을_이어받는다() throws Exception {
        mvc.perform(post("/api/criteria-versions").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"postMealMinutes\":60,\"measureSlots\":[\"LUNCH_AFTER\",\"DINNER_AFTER\"]}"))
                .andExpect(status().isCreated());
        long lunch = mealStartedNow("LUNCH");
        long dinner = mealStartedNow("DINNER");
        jdbc.update("UPDATE reminders SET status = 'SENT', sent_at = now() WHERE meal_id = ?", lunch);
        long first = createPostMeal(lunch);
        long second = createPostMeal(lunch);
        assertThat(((Number) reminderOf(lunch).get("reading_id")).longValue()).isEqualTo(first);

        mvc.perform(patch("/api/readings/" + first).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealId\":" + dinner + "}"))
                .andExpect(status().isOk());

        Map<String, Object> lunchReminder = reminderOf(lunch);
        assertThat(lunchReminder.get("status")).isEqualTo("DONE");   // 놓친 측정(SENT)이 아님
        assertThat(((Number) lunchReminder.get("reading_id")).longValue()).isEqualTo(second);
    }

    @Test
    void 혈당을_점심에서_저녁으로_옮겼다가_다시_점심으로_옮기면_점심_알림이_다시_붙는다() throws Exception {
        mvc.perform(post("/api/criteria-versions").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"postMealMinutes\":60,\"measureSlots\":[\"LUNCH_AFTER\",\"DINNER_AFTER\"]}"))
                .andExpect(status().isCreated());
        long lunch = mealStartedNow("LUNCH");
        long dinner = mealStartedNow("DINNER");
        // 점심 알림은 안 보냈는데 울릴 시각이 지났다고 침 → 풀면 SKIPPED가 됨
        jdbc.update("UPDATE reminders SET scheduled_at = now() - interval '1 minute' WHERE meal_id = ?", lunch);
        long id = createPostMeal(lunch);

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealId\":" + dinner + "}"))
                .andExpect(status().isOk());
        assertThat(reminderOf(lunch).get("status")).isEqualTo("SKIPPED");

        mvc.perform(patch("/api/readings/" + id).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealId\":" + lunch + "}"))
                .andExpect(status().isOk());
        Map<String, Object> lunchReminder = reminderOf(lunch);
        assertThat(lunchReminder.get("status")).isEqualTo("DONE");
        assertThat(((Number) lunchReminder.get("reading_id")).longValue()).isEqualTo(id);
        Map<String, Object> dinnerReminder = reminderOf(dinner);
        assertThat(dinnerReminder.get("status")).isEqualTo("SCHEDULED");   // 저녁 알림은 풀려서 다시 예약 상태
        assertThat(dinnerReminder.get("reading_id")).isNull();
    }

    @Test
    void 알림을_끝낸_혈당을_지우면_알림이_풀려서_놓친_측정으로_돌아간다() throws Exception {
        long mealId = lunchWithReminder();
        jdbc.update("UPDATE reminders SET status = 'SENT', sent_at = now() WHERE meal_id = ?", mealId);
        long id = createPostMeal(mealId);
        assertThat(reminderOf(mealId).get("status")).isEqualTo("DONE");

        mvc.perform(delete("/api/readings/" + id).cookie(access)).andExpect(status().isOk());

        Map<String, Object> reminder = reminderOf(mealId);
        assertThat(reminder.get("status")).isEqualTo("SENT");
        assertThat(reminder.get("reading_id")).isNull();
    }

    // 지금 시작한 식사 (병원 기준이 있으면 식후 알림이 예약됨)
    private long mealStartedNow(String mealSlot) throws Exception {
        String body = mvc.perform(post("/api/meals").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mealSlot\":\"" + mealSlot + "\",\"startedAt\":\"" + Instant.now() + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.mealId")).longValue();
    }

    @Test
    void 로그인_안_하면_401() throws Exception {
        mvc.perform(get("/api/readings")
                        .param("from", today().toString()).param("to", today().toString()))
                .andExpect(status().isUnauthorized());
    }
}
