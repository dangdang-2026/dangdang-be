package com.dangdang.domain.visit;

import com.dangdang.domain.user.entity.User;
import com.dangdang.domain.user.repository.UserRepository;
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
import org.springframework.test.web.servlet.ResultActions;

import java.sql.Timestamp;
import java.time.Instant;
import com.dangdang.global.config.ClockConfig;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;

import static com.dangdang.support.TestConsents.grantSensitive;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 진료 리포트 흐름 테스트
@SpringBootTest
@AutoConfigureMockMvc
class VisitReportFlowTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    Cookie access;   // 지수(주인공)
    Cookie other;    // 남의 것 확인용 다른 사용자
    long careSiteId;
    long visitId;

    @BeforeEach
    void setUp() throws Exception {
        access = signupAndLogin("jisu@x.com");
        other = signupAndLogin("minho@x.com");
        careSiteId = createCareSite(access);
        visitId = createVisit(access, "2026-10-14T10:00:00+09:00");
    }

    @AfterEach
    void clean() { // users를 지우면 saved_reports·visits·care_sites도 같이 지워짐 (ON DELETE CASCADE)
        jdbc.update("DELETE FROM users");
        redis.getConnectionFactory().getConnection().serverCommands().flushDb();
    }

    // ---------- 저장 ----------

    @Test
    void 기간_직접_리포트를_저장하면_201과_id() throws Exception {
        long id = saveAndGetId(access, custom("2026-10-01", "2026-10-14", careSiteId), 201);

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM saved_reports WHERE id = ?", id);
        assertThat(row.get("kind")).isEqualTo("CUSTOM");
        assertThat(row.get("from_date").toString()).isEqualTo("2026-10-01");
        assertThat(row.get("to_date").toString()).isEqualTo("2026-10-14");
        assertThat(row.get("visit_id")).isNull();
        assertThat(((Number) row.get("care_site_id")).longValue()).isEqualTo(careSiteId);
    }

    @Test
    void 진료용_리포트는_진료_일정만_저장하고_기간과_병원은_저장하지_않는다() throws Exception {
        long visitWithCareSite = createVisitAt(access, "2026-10-14T10:00:00+09:00", careSiteId);
        // 화면이 기간·병원을 보내도 안 씀
        long id = saveAndGetId(access, "{\"kind\":\"VISIT\",\"visitId\":" + visitWithCareSite
                + ",\"from\":\"2026-01-01\",\"to\":\"2026-01-05\",\"careSiteId\":" + createCareSite(other) + "}", 201);

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM saved_reports WHERE id = ?", id);
        assertThat(row.get("kind")).isEqualTo("VISIT");
        assertThat(((Number) row.get("visit_id")).longValue()).isEqualTo(visitWithCareSite);
        assertThat(row.get("from_date")).isNull();
        assertThat(row.get("to_date")).isNull();
        assertThat(row.get("care_site_id")).isNull();
    }

    @Test
    void 같은_리포트를_다시_저장하면_새로_만들지_않고_기존_id를_200() throws Exception {
        long first = saveAndGetId(access, custom("2026-10-01", "2026-10-14", null), 201);
        long again = saveAndGetId(access, custom("2026-10-01", "2026-10-14", null), 200);
        assertThat(again).isEqualTo(first);

        long visitFirst = saveAndGetId(access, visit(visitId), 201);
        long visitAgain = saveAndGetId(access, visit(visitId), 200);
        assertThat(visitAgain).isEqualTo(visitFirst);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM saved_reports", Long.class)).isEqualTo(2);
    }

    @Test
    void 진료용은_기간을_바꿔_보내도_진료_일정_하나에_한_번만_저장된다() throws Exception {
        long id = saveAndGetId(access, "{\"kind\":\"VISIT\",\"visitId\":" + visitId
                + ",\"from\":\"2026-10-01\",\"to\":\"2026-10-13\"}", 201);
        assertThat(saveAndGetId(access, "{\"kind\":\"VISIT\",\"visitId\":" + visitId
                + ",\"from\":\"2026-09-01\",\"to\":\"2026-10-10\"}", 200)).isEqualTo(id);

        // 일정 병원을 바꿔도 같은 진료 리포트
        mvc.perform(patch("/api/visits/" + visitId).cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content("{\"careSiteId\":" + careSiteId + "}")).andExpect(status().isOk());
        assertThat(saveAndGetId(access, visit(visitId), 200)).isEqualTo(id);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM saved_reports", Long.class)).isEqualTo(1);
    }

    @Test
    void 기간이나_종류나_진료_일정이_다르면_따로_저장된다() throws Exception {
        long base = saveAndGetId(access, custom("2026-10-01", "2026-10-14", null), 201);
        long otherTo = saveAndGetId(access, custom("2026-10-01", "2026-10-15", null), 201);
        long asVisit = saveAndGetId(access, visit(visitId), 201);
        long otherVisit = saveAndGetId(access, visit(createVisit(access, "2026-10-15T10:00:00+09:00")), 201);
        assertThat(java.util.Set.of(base, otherTo, asVisit, otherVisit)).hasSize(4);
    }

    @Test
    void 기간_직접은_같은_기간이라도_병원이_다르면_따로_저장된다() throws Exception {
        long secondCareSite = createCareSite(access);
        long withFirst = saveAndGetId(access, custom("2026-10-01", "2026-10-14", careSiteId), 201);
        long withSecond = saveAndGetId(access, custom("2026-10-01", "2026-10-14", secondCareSite), 201);
        long withoutCareSite = saveAndGetId(access, custom("2026-10-01", "2026-10-14", null), 201);
        assertThat(java.util.Set.of(withFirst, withSecond, withoutCareSite)).hasSize(3);

        assertThat(saveAndGetId(access, custom("2026-10-01", "2026-10-14", secondCareSite), 200)).isEqualTo(withSecond);
        assertThat(saveAndGetId(access, custom("2026-10-01", "2026-10-14", null), 200)).isEqualTo(withoutCareSite);
    }

    @Test
    void 날짜_미정_일정은_진료용으로_저장할_수_없다() throws Exception {
        save(access, visit(createVisitWithoutDate(access)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40003"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM saved_reports", Long.class)).isZero();
    }

    @Test
    void 남이_같은_기간을_저장해도_내_리포트와_섞이지_않는다() throws Exception {
        long mine = saveAndGetId(access, custom("2026-10-01", "2026-10-14", null), 201);
        long others = saveAndGetId(other, custom("2026-10-01", "2026-10-14", null), 201);
        assertThat(others).isNotEqualTo(mine);
    }

    @Test
    void from이_to보다_늦으면_400() throws Exception {
        save(access, custom("2026-10-14", "2026-10-01", null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        saveAndGetId(access, custom("2026-10-14", "2026-10-14", null), 201);   // 하루짜리는 됨
    }

    @Test
    void 기간이_300일을_넘거나_2000년에서_2100년_밖이면_400() throws Exception {
        saveAndGetId(access, custom("2026-01-01", "2026-10-27", null), 201);   // 300일 (끝 경계)
        save(access, custom("2026-01-01", "2026-10-28", null))                 // 301일
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        save(access, custom("1999-12-31", "2000-01-02", null)).andExpect(status().isBadRequest());
        save(access, custom("2100-12-31", "2101-01-01", null)).andExpect(status().isBadRequest());
        save(access, custom("+999999999-12-01", "+999999999-12-31", null)).andExpect(status().isBadRequest());
    }

    @Test
    void 종류와_진료_일정이_안_맞으면_400() throws Exception {
        save(access, "{\"kind\":\"VISIT\",\"from\":\"2026-10-01\",\"to\":\"2026-10-13\"}")   // 진료용인데 일정 없음
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        save(access, "{\"kind\":\"CUSTOM\",\"from\":\"2026-10-01\",\"to\":\"2026-10-13\",\"visitId\":" + visitId + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
    }

    @Test
    void 필수값이_없거나_형식이_틀리면_400() throws Exception {
        save(access, "{\"from\":\"2026-10-01\",\"to\":\"2026-10-13\"}").andExpect(status().isBadRequest());
        save(access, "{\"kind\":\"CUSTOM\",\"to\":\"2026-10-13\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        save(access, "{\"kind\":\"CUSTOM\",\"from\":\"2026-10-01\"}").andExpect(status().isBadRequest());
        save(access, "{\"kind\":\"WEEKLY\",\"from\":\"2026-10-01\",\"to\":\"2026-10-13\"}").andExpect(status().isBadRequest());
        save(access, "{\"kind\":\"CUSTOM\",\"from\":\"2026/10/01\",\"to\":\"2026-10-13\"}").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM saved_reports", Long.class)).isZero();
    }

    @Test
    void 남의_진료_일정이나_지운_일정이면_404() throws Exception {
        long othersVisit = createVisit(other, "2026-10-14T10:00:00+09:00");
        save(access, visit(othersVisit))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40401"));

        mvc.perform(delete("/api/visits/" + visitId).cookie(access)).andExpect(status().isOk());
        save(access, visit(visitId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40401"));
    }

    @Test
    void 남의_병원이나_지운_병원이면_404() throws Exception {
        long othersCareSite = createCareSite(other);
        save(access, custom("2026-10-01", "2026-10-14", othersCareSite))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("CARE_SITE_40401"));

        mvc.perform(delete("/api/care-sites/" + careSiteId).cookie(access)).andExpect(status().isOk());
        save(access, custom("2026-10-01", "2026-10-14", careSiteId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("CARE_SITE_40401"));
    }

    @Test
    void 로그인하지_않으면_401() throws Exception {
        mvc.perform(post("/api/visit-reports").contentType(MediaType.APPLICATION_JSON)
                        .content(custom("2026-10-01", "2026-10-14", null)))
                .andExpect(status().isUnauthorized());
    }

    // ---------- 진료 리포트 조회 ----------
    // 기록은 전부 지난 날짜로 만듦 (10/1 앞 진료, 10/14 이번 진료 → 기간 10/1~10/13)

    @Test
    void 진료_리포트는_앞_진료일부터_진료_전날까지_기록을_센다() throws Exception {
        createVisit(access, "2026-10-01T09:00:00+09:00");                 // 앞 진료
        mvc.perform(patch("/api/visits/" + visitId).cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content("{\"careSiteId\":" + careSiteId + "}")).andExpect(status().isOk());
        criteria(access, "{\"fastingTarget\":95,\"postMealTarget\":140,\"postMealMinutes\":60,"
                + "\"measureSlots\":[\"FASTING\",\"LUNCH_AFTER\"],\"sourceNote\":\"9/1 안내\",\"effectiveFrom\":\"2026-09-01\"}");
        criteria(access, "{\"fastingTarget\":95,\"postMealTarget\":120,\"effectiveFrom\":\"2026-10-07\"}");
        jdbc.update("INSERT INTO pregnancies (user_id, due_date, state, created_at, updated_at)"
                + " VALUES (?, '2027-01-20', 'PREGNANT', now(), now())", userId("jisu@x.com"));

        reading(access, 100, "FASTING", "FASTING", "2026-09-30T08:00:00+09:00");     // 기간 앞 → 빠짐
        long first = reading(access, 96, "FASTING", "FASTING", "2026-10-01T08:00:00+09:00");   // 95 이상 → 목표 밖
        reading(access, 90, "FASTING", "FASTING", "2026-10-02T08:00:00+09:00");
        reading(access, 130, "POST_MEAL", "LUNCH_AFTER", "2026-10-03T13:00:00+09:00"); // 그때 기준 140 → 안
        reading(access, 130, "POST_MEAL", "LUNCH_AFTER", "2026-10-08T13:00:00+09:00"); // 바뀐 기준 120 → 밖
        reading(access, 65, "OTHER", null, "2026-10-09T20:00:00+09:00");               // 70 미만, 목표 비교 없음
        reading(access, 99, "FASTING", "FASTING", "2026-10-14T08:00:00+09:00");       // 진료 날 → 빠짐
        reading(other, 300, "FASTING", "FASTING", "2026-10-05T08:00:00+09:00");       // 남의 기록 → 빠짐
        jdbc.update("UPDATE readings SET entered_late = false WHERE id = ?", first);   // 나머지는 지금 적어서 늦게 적음

        long jisu = userId("jisu@x.com");
        reminder(jisu, "FASTING", "2026-10-05T08:00:00+09:00", "SENT");         // 빈칸
        reminder(jisu, "DINNER_AFTER", "2026-10-06T19:00:00+09:00", "OPENED");  // 빈칸
        reminder(jisu, "FASTING", "2026-10-07T08:00:00+09:00", "DONE");         // 잼 → 안 셈
        reminder(jisu, "FASTING", "2026-09-30T08:00:00+09:00", "SENT");         // 기간 밖
        reminder(jisu, "FASTING", "2026-10-14T08:00:00+09:00", "SENT");         // 기간 밖

        question(visitId, "공복 수치가 괜찮은지");
        question(visitId, "식후 2시간으로 바꿔도 되는지");

        report(access, visitId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("VISIT"))
                .andExpect(jsonPath("$.data.from").value("2026-10-01"))
                .andExpect(jsonPath("$.data.to").value("2026-10-13"))
                .andExpect(jsonPath("$.data.visitId").value(visitId))
                .andExpect(jsonPath("$.data.visitDate").value("2026-10-14"))
                .andExpect(jsonPath("$.data.careSite.careSiteId").value(careSiteId))
                .andExpect(jsonPath("$.data.careSite.name").value("당당산부인과"))
                .andExpect(jsonPath("$.data.displayName").value("테스트"))
                .andExpect(jsonPath("$.data.pregnancyWeeks.from").value(24))
                .andExpect(jsonPath("$.data.pregnancyWeeks.to").value(25))
                // 기준: 시작일에 적용 중이던 9/1 기준 + 기간 안에 바뀐 10/7 기준
                .andExpect(jsonPath("$.data.criteria", hasSize(2)))
                .andExpect(jsonPath("$.data.criteria[0].effectiveFrom").value("2026-09-01"))
                .andExpect(jsonPath("$.data.criteria[0].postMealTarget").value(140))
                .andExpect(jsonPath("$.data.criteria[0].postMealMinutes").value(60))
                .andExpect(jsonPath("$.data.criteria[0].measureSlots", contains("FASTING", "LUNCH_AFTER")))
                .andExpect(jsonPath("$.data.criteria[0].sourceNote").value("9/1 안내"))
                .andExpect(jsonPath("$.data.criteria[1].effectiveFrom").value("2026-10-07"))
                .andExpect(jsonPath("$.data.criteria[1].postMealTarget").value(120))
                .andExpect(jsonPath("$.data.summary.measured").value(5))
                .andExpect(jsonPath("$.data.summary.missed").value(2))
                .andExpect(jsonPath("$.data.summary.enteredLate").value(4))
                .andExpect(jsonPath("$.data.summary.below70").value(1))
                .andExpect(jsonPath("$.data.summary.above200").value(0))
                .andExpect(jsonPath("$.data.summary.outOfTarget").value(2))
                .andExpect(jsonPath("$.data.summary.inTargetRate").value(0.5))   // 목표와 비교한 4개 중 2개
                .andExpect(jsonPath("$.data.summary.compared").value(true))
                // 잴 때별: 하루 순서, 기록이 없어도 빈칸이 있는 잴 때(저녁 식후)는 나옴, 잴 때 없는 기록은 맨 뒤
                .andExpect(jsonPath("$.data.slots", hasSize(4)))
                .andExpect(jsonPath("$.data.slots[0].slot").value("FASTING"))
                .andExpect(jsonPath("$.data.slots[0].measured").value(2))
                .andExpect(jsonPath("$.data.slots[0].outOfTarget").value(1))
                .andExpect(jsonPath("$.data.slots[0].missed").value(1))
                .andExpect(jsonPath("$.data.slots[1].slot").value("LUNCH_AFTER"))
                .andExpect(jsonPath("$.data.slots[1].measured").value(2))
                .andExpect(jsonPath("$.data.slots[1].outOfTarget").value(1))
                .andExpect(jsonPath("$.data.slots[1].missed").value(0))
                .andExpect(jsonPath("$.data.slots[2].slot").value("DINNER_AFTER"))
                .andExpect(jsonPath("$.data.slots[2].measured").value(0))
                .andExpect(jsonPath("$.data.slots[2].missed").value(1))
                .andExpect(jsonPath("$.data.slots[3].slot").value(nullValue()))
                .andExpect(jsonPath("$.data.slots[3].measured").value(1))
                .andExpect(jsonPath("$.data.slots[3].missed").value(0))
                // 원값 표 「–」: 놓친 알림의 날짜·잴 때 (알림 시각 순). 개수 = summary.missed
                .andExpect(jsonPath("$.data.missedCells", hasSize(2)))
                .andExpect(jsonPath("$.data.missedCells[0].date").value("2026-10-05"))
                .andExpect(jsonPath("$.data.missedCells[0].slot").value("FASTING"))
                .andExpect(jsonPath("$.data.missedCells[1].date").value("2026-10-06"))
                .andExpect(jsonPath("$.data.missedCells[1].slot").value("DINNER_AFTER"))
                // 원값 표: 잰 시각 오래된 순
                .andExpect(jsonPath("$.data.readings", hasSize(5)))
                .andExpect(jsonPath("$.data.readings[0].readingId").value(first))
                .andExpect(jsonPath("$.data.readings[0].value").value(96))
                .andExpect(jsonPath("$.data.readings[0].aboveTarget").value(true))
                .andExpect(jsonPath("$.data.readings[0].enteredLate").value(false))
                .andExpect(jsonPath("$.data.readings[0].meterLimit").value(nullValue()))   // 숫자로 적음
                .andExpect(jsonPath("$.data.readings[0].expectedAt").value(nullValue()))   // 공복은 재야 할 시각 없음
                .andExpect(jsonPath("$.data.readings[0].timing").value(nullValue()))
                .andExpect(jsonPath("$.data.readings[1].timing").value(nullValue()))       // 식사 없는 식후도 모름
                .andExpect(jsonPath("$.data.readings[2].aboveTarget").value(false))
                .andExpect(jsonPath("$.data.readings[4].readingType").value("OTHER"))
                .andExpect(jsonPath("$.data.readings[4].aboveTarget").value(nullValue()))
                .andExpect(jsonPath("$.data.questionCount").value(2));
    }

    @Test
    void 리포트에_기간_안_식단이_음식이름과_함께_나온다() throws Exception {
        createVisit(access, "2026-10-01T09:00:00+09:00");                 // 앞 진료 → 기간 10/1~10/13 (이번 진료는 setUp 10/14)
        seedMeal("jisu@x.com", "LUNCH", "2026-09-30T12:00:00+09:00", "기간밖음식");   // 기간 앞 → 빠짐
        long lunch = seedMeal("jisu@x.com", "LUNCH", "2026-10-03T12:00:00+09:00", "김치볶음밥", "계란국");
        seedMeal("jisu@x.com", "DINNER", "2026-10-14T19:00:00+09:00", "진료날음식");  // 진료 날 → 빠짐

        report(access, visitId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.meals", hasSize(1)))
                .andExpect(jsonPath("$.data.meals[0].mealId").value((int) lunch))
                .andExpect(jsonPath("$.data.meals[0].mealSlot").value("LUNCH"))
                .andExpect(jsonPath("$.data.meals[0].foods", contains("김치볶음밥", "계란국")))
                .andExpect(jsonPath("$.data.meals[0].edited").value(false));
    }

    @Test
    void 앞으로의_진료는_기간_끝이_오늘까지만_간다() throws Exception {
        // 미래 진료 일정 → to가 진료 전날(미래)이 아니라 오늘까지 (기록 없는 미래 제외, #249)
        LocalDate today = LocalDate.now(ClockConfig.KST);   // KST는 DST가 없어 항상 +09:00
        long futureVisit = createVisit(access, today.plusDays(10) + "T10:00:00+09:00");
        reading(access, 90, "FASTING", "FASTING", today.minusDays(1) + "T12:00:00+09:00");

        report(access, futureVisit)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.to").value(today.toString()));   // 진료 전날(미래)이 아니라 오늘
    }

    @Test
    void 앞_진료가_없으면_첫_기록일부터이고_기록도_없으면_전날_하루() throws Exception {
        report(access, visitId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.from").value("2026-10-13"))
                .andExpect(jsonPath("$.data.to").value("2026-10-13"))
                .andExpect(jsonPath("$.data.summary.measured").value(0))
                .andExpect(jsonPath("$.data.summary.inTargetRate").value(nullValue()))
                .andExpect(jsonPath("$.data.summary.compared").value(false))
                .andExpect(jsonPath("$.data.slots", hasSize(0)))
                .andExpect(jsonPath("$.data.readings", hasSize(0)))
                .andExpect(jsonPath("$.data.criteria", hasSize(0)))
                .andExpect(jsonPath("$.data.careSite").value(nullValue()))
                .andExpect(jsonPath("$.data.pregnancyWeeks").value(nullValue()))
                .andExpect(jsonPath("$.data.questionCount").value(0));

        reading(access, 110, "FASTING", "FASTING", "2026-10-05T08:00:00+09:00");
        report(access, visitId)
                .andExpect(jsonPath("$.data.from").value("2026-10-05"))
                .andExpect(jsonPath("$.data.summary.measured").value(1))
                .andExpect(jsonPath("$.data.summary.compared").value(false));   // 기준이 없으면 비교 안 함
    }

    @Test
    void 같은_날_진료는_앞_진료로_치지_않고_지운_진료도_안_친다() throws Exception {
        createVisit(access, "2026-10-14T08:00:00+09:00");   // 같은 날 더 이른 시각
        long deleted = createVisit(access, "2026-10-10T09:00:00+09:00");
        mvc.perform(delete("/api/visits/" + deleted).cookie(access)).andExpect(status().isOk());
        createVisit(access, "2026-10-03T09:00:00+09:00");

        report(access, visitId).andExpect(jsonPath("$.data.from").value("2026-10-03"));
    }

    @Test
    void 기간이_300일을_넘으면_끝에서_300일만() throws Exception {
        reading(access, 90, "FASTING", "FASTING", "2025-11-01T08:00:00+09:00");
        report(access, visitId)
                .andExpect(jsonPath("$.data.from").value(LocalDate.of(2026, 10, 13).minusDays(299).toString()))
                .andExpect(jsonPath("$.data.summary.measured").value(0));
    }

    @Test
    void 진료_날짜가_미정이면_400() throws Exception {
        long undecided = createVisitWithoutDate(access);
        report(access, undecided)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40003"));
    }

    @Test
    void 남의_일정이나_지운_일정의_리포트는_404() throws Exception {
        long othersVisit = createVisit(other, "2026-10-14T10:00:00+09:00");
        report(access, othersVisit)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40401"));

        mvc.perform(delete("/api/visits/" + visitId).cookie(access)).andExpect(status().isOk());
        report(access, visitId).andExpect(status().isNotFound());
    }

    @Test
    void 지운_병원은_리포트에_안_나온다() throws Exception {
        mvc.perform(patch("/api/visits/" + visitId).cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content("{\"careSiteId\":" + careSiteId + "}")).andExpect(status().isOk());
        mvc.perform(delete("/api/care-sites/" + careSiteId).cookie(access)).andExpect(status().isOk());
        report(access, visitId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.careSite").value(nullValue()));
    }

    @Test
    void 지난_날짜로_기준을_다시_고치면_그날_잰_기록도_새_기준으로_판정한다() throws Exception {
        criteria(access, "{\"fastingTarget\":95,\"effectiveFrom\":\"2026-10-05\"}");    // v1
        reading(access, 96, "FASTING", "FASTING", "2026-10-05T08:00:00+09:00");         // 저장할 땐 v1 → 밖
        criteria(access, "{\"fastingTarget\":100,\"effectiveFrom\":\"2026-10-05\"}");   // 같은 날짜로 v2 (지난 날짜라 다시 붙임)

        report(access, visitId)
                .andExpect(jsonPath("$.data.from").value("2026-10-05"))
                .andExpect(jsonPath("$.data.readings[0].aboveTarget").value(false))   // v2(100 미만) → 안
                .andExpect(jsonPath("$.data.criteria", hasSize(1)))
                .andExpect(jsonPath("$.data.criteria[0].fastingTarget").value(100));
    }

    @Test
    void 빈칸은_잴_때별_개수와_날짜까지_주고_200_이상도_센다() throws Exception {
        createVisit(access, "2026-10-01T09:00:00+09:00");   // 기간 10/1~10/13
        reading(access, 210, "POST_MEAL", "DINNER_AFTER", "2026-10-03T19:00:00+09:00");   // 200 이상
        reading(access, 200, "POST_MEAL", "DINNER_AFTER", "2026-10-04T19:00:00+09:00");   // 200도 이상
        reading(access, 199, "POST_MEAL", "DINNER_AFTER", "2026-10-05T19:00:00+09:00");
        long jisu = userId("jisu@x.com");
        reminder(jisu, "BREAKFAST_AFTER", "2026-10-04T09:00:00+09:00", "SENT");       // 아침 식후 빈칸 (그 잴 때 기록 0개)
        reminder(jisu, "BREAKFAST_AFTER", "2026-10-02T09:00:00+09:00", "DISMISSED");  // 건너뛴 끼니도 빈칸
        long mealId = jdbc.queryForObject(
                "INSERT INTO meals (user_id, meal_slot, started_at, deleted_at) VALUES (?, 'LUNCH', ?, ?) RETURNING id",
                Long.class, jisu, at("2026-10-06T12:00:00+09:00"), at("2026-10-06T13:00:00+09:00"));
        jdbc.update("INSERT INTO reminders (user_id, meal_id, slot, scheduled_at, status) VALUES (?, ?, 'LUNCH_AFTER', ?, 'SENT')",
                jisu, mealId, at("2026-10-06T13:00:00+09:00"));                       // 지운 식사의 알림 → 안 셈

        report(access, visitId)
                .andExpect(jsonPath("$.data.summary.above200").value(2))
                .andExpect(jsonPath("$.data.summary.missed").value(2))
                .andExpect(jsonPath("$.data.slots", hasSize(2)))
                .andExpect(jsonPath("$.data.slots[0].slot").value("BREAKFAST_AFTER"))
                .andExpect(jsonPath("$.data.slots[0].measured").value(0))
                .andExpect(jsonPath("$.data.slots[0].outOfTarget").value(0))
                .andExpect(jsonPath("$.data.slots[0].missed").value(2))
                .andExpect(jsonPath("$.data.slots[1].slot").value("DINNER_AFTER"))
                .andExpect(jsonPath("$.data.slots[1].measured").value(3))
                .andExpect(jsonPath("$.data.slots[1].missed").value(0))
                .andExpect(jsonPath("$.data.missedCells", hasSize(2)))
                .andExpect(jsonPath("$.data.missedCells[0].date").value("2026-10-02"))
                .andExpect(jsonPath("$.data.missedCells[0].slot").value("BREAKFAST_AFTER"))
                .andExpect(jsonPath("$.data.missedCells[1].date").value("2026-10-04"));
    }

    @Test
    void 자정을_넘긴_식후_알림의_빈칸은_식사한_날로_센다() throws Exception {
        createVisit(access, "2026-10-01T09:00:00+09:00");   // 기간 10/1~10/13
        long jisu = userId("jisu@x.com");
        long lastNight = meal(jisu, "2026-10-13T23:30:00+09:00");     // 기간 마지막 날 밤 식사, 알림은 다음 날 0:30
        jdbc.update("INSERT INTO reminders (user_id, meal_id, slot, scheduled_at, status) VALUES (?, ?, 'DINNER_AFTER', ?, 'SENT')",
                jisu, lastNight, at("2026-10-14T00:30:00+09:00"));
        long beforePeriod = meal(jisu, "2026-09-30T23:30:00+09:00");   // 기간 전날 밤 식사 → 알림이 10/1이어도 안 셈
        jdbc.update("INSERT INTO reminders (user_id, meal_id, slot, scheduled_at, status) VALUES (?, ?, 'DINNER_AFTER', ?, 'SENT')",
                jisu, beforePeriod, at("2026-10-01T00:30:00+09:00"));

        report(access, visitId)
                .andExpect(jsonPath("$.data.summary.missed").value(1))
                .andExpect(jsonPath("$.data.missedCells", hasSize(1)))
                .andExpect(jsonPath("$.data.missedCells[0].date").value("2026-10-13"))
                .andExpect(jsonPath("$.data.missedCells[0].slot").value("DINNER_AFTER"));
    }

    @Test
    void 식후_혈당을_재야_할_시각보다_늦게_재면_리포트에_LATE() throws Exception {
        criteria(access, "{\"postMealMinutes\":60,\"measureSlots\":[\"LUNCH_AFTER\"],\"effectiveFrom\":\"2026-10-01\"}");
        long jisu = userId("jisu@x.com");
        // 식사는 SQL로 넣어서 알림이 없음 → 재야 할 시각 = 식사 시작 + 병원 식후 60분
        long lateMeal = meal(jisu, "2026-10-10T12:00:00+09:00");
        long onTimeMeal = meal(jisu, "2026-10-11T12:00:00+09:00");
        postMealReading(118, "2026-10-10T13:25:00+09:00", lateMeal);     // 25분 늦게
        postMealReading(118, "2026-10-11T13:10:00+09:00", onTimeMeal);   // 15분 안

        report(access, visitId)                              // 진료 10-14 → 기간 끝 10-13
                .andExpect(jsonPath("$.data.readings", hasSize(2)))
                .andExpect(jsonPath("$.data.readings[0].expectedAt").value("2026-10-10T04:00:00Z"))   // 12:00 + 60분 (KST)
                .andExpect(jsonPath("$.data.readings[0].timing").value("LATE"))
                .andExpect(jsonPath("$.data.readings[1].expectedAt").value("2026-10-11T04:00:00Z"))
                .andExpect(jsonPath("$.data.readings[1].timing").value("ON_TIME"));
    }

    @Test
    void HI로_적은_혈당은_리포트_표에_HI로_나오고_200_이상으로_LO는_70_미만으로_센다() throws Exception {
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"meterLimit\":\"HI\",\"measuredAt\":\"2026-10-06T08:00:00+09:00\","
                                + "\"readingType\":\"FASTING\",\"slot\":\"FASTING\"}"))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"meterLimit\":\"LO\",\"measuredAt\":\"2026-10-07T08:00:00+09:00\","
                                + "\"readingType\":\"FASTING\",\"slot\":\"FASTING\"}"))
                .andExpect(status().isCreated());

        report(access, visitId)                              // 앞 진료 없음 → 첫 혈당 10-06 ~ 10-13
                .andExpect(jsonPath("$.data.readings[0].value").value(600))
                .andExpect(jsonPath("$.data.readings[0].meterLimit").value("HI"))
                .andExpect(jsonPath("$.data.readings[1].value").value(20))
                .andExpect(jsonPath("$.data.readings[1].meterLimit").value("LO"))
                .andExpect(jsonPath("$.data.summary.above200").value(1))
                .andExpect(jsonPath("$.data.summary.below70").value(1));
    }

    @Test
    void 리포트_혈당_줄에_수정됨_여부와_처음_값이_담긴다() throws Exception {
        long edited = reading(access, 150, "FASTING", "FASTING", "2026-10-05T08:00:00+09:00");
        long untouched = reading(access, 90, "FASTING", "FASTING", "2026-10-06T08:00:00+09:00");
        // edited 기록을 「처음 128 → 150으로 고침」으로 만든다 (혈당 수정과 같은 칸: original_value · edited_at)
        jdbc.update("UPDATE readings SET original_value = 128, edited_at = now() WHERE id = ?", edited);

        report(access, visitId)                              // 앞 진료 없음 → 첫 혈당 10-05 ~ 10-13
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.readings", hasSize(2)))
                .andExpect(jsonPath("$.data.readings[0].readingId").value((int) edited))
                .andExpect(jsonPath("$.data.readings[0].edited").value(true))
                .andExpect(jsonPath("$.data.readings[0].originalValue").value(128))
                .andExpect(jsonPath("$.data.readings[1].readingId").value((int) untouched))
                .andExpect(jsonPath("$.data.readings[1].edited").value(false))
                .andExpect(jsonPath("$.data.readings[1].originalValue").value(nullValue()));
    }

    @Test
    void 임신_주수는_리포트_기간과_겹치는_임신으로_센다() throws Exception {
        createVisit(access, "2026-10-01T09:00:00+09:00");   // 기간 10/1~10/13
        long jisu = userId("jisu@x.com");
        // 리포트 기간의 임신 (출산 뒤 끝남) + 지금 진행 중인 다음 임신 (리포트 기간과 안 겹침)
        jdbc.update("INSERT INTO pregnancies (user_id, due_date, delivery_date, state, created_at, updated_at)"
                + " VALUES (?, '2026-12-01', '2026-11-10', 'ENDED', now(), now())", jisu);
        jdbc.update("INSERT INTO pregnancies (user_id, due_date, state, created_at, updated_at)"
                + " VALUES (?, '2027-09-01', 'PREGNANT', now(), now())", jisu);

        LocalDate start = LocalDate.of(2026, 12, 1).minusDays(280);
        report(access, visitId)
                .andExpect(jsonPath("$.data.pregnancyWeeks.from")
                        .value((int) (ChronoUnit.DAYS.between(start, LocalDate.of(2026, 10, 1)) / 7)))
                .andExpect(jsonPath("$.data.pregnancyWeeks.to")
                        .value((int) (ChronoUnit.DAYS.between(start, LocalDate.of(2026, 10, 13)) / 7)));
    }

    @Test
    void 다른_상황이면_리포트에도_주수를_넣지_않는다() throws Exception {
        createVisit(access, "2026-10-01T09:00:00+09:00");   // 기간 10/1~10/13
        long jisu = userId("jisu@x.com");
        // 옛 임신도 기간과 겹치지만, 가장 최근 임신이 다른 상황이면 옛 임신 주수로 넘어가지 않고 비운다
        jdbc.update("INSERT INTO pregnancies (user_id, due_date, delivery_date, state, created_at, updated_at)"
                + " VALUES (?, '2026-10-20', '2026-10-12', 'ENDED', now(), now())", jisu);
        jdbc.update("INSERT INTO pregnancies (user_id, due_date, state, created_at, updated_at)"
                + " VALUES (?, '2026-12-20', 'PAUSED', now(), now())", jisu);

        report(access, visitId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.pregnancyWeeks").value(nullValue()));
    }

    @Test
    void 기간이_출산을_넘으면_출산_뒤_날짜의_주수는_비운다() throws Exception {
        jdbc.update("INSERT INTO pregnancies (user_id, due_date, delivery_date, state, created_at, updated_at)"
                + " VALUES (?, '2026-10-20', '2026-10-05', 'POSTPARTUM', now(), now())", userId("jisu@x.com"));
        long id = saveAndGetId(access, custom("2026-10-01", "2026-10-10", null), 201);
        savedReport(access, id)
                .andExpect(jsonPath("$.data.pregnancyWeeks.from").value((280 - 19) / 7))   // 10/1은 예정일 19일 전
                .andExpect(jsonPath("$.data.pregnancyWeeks.to").value(nullValue()));       // 10/10은 출산(10/5) 뒤
    }

    // ---------- 저장한 리포트 조회 ----------

    @Test
    void 인슐린은_원값_표에_맞은_그대로만_나오고_혈당_숫자엔_안_섞인다() throws Exception {
        report(access, visitId).andExpect(jsonPath("$.data.insulinLogs", hasSize(0)));   // 없으면 []

        reading(access, 110, "FASTING", "FASTING", "2026-10-05T08:00:00+09:00");             // 기간 시작 = 첫 혈당 기록일
        insulin(access, "BEDTIME", null, "10", "2026-10-04T22:00:00+09:00");                 // 기간 앞 → 안 나옴
        long dinner = insulin(access, "MEAL", "DINNER", "6", "2026-10-06T18:00:00+09:00");
        long bedtime = insulin(access, "BEDTIME", null, "10.5", "2026-10-07T22:00:00+09:00");
        insulin(access, "MEAL", "BREAKFAST", "4", "2026-10-14T08:00:00+09:00");             // 진료 당일 → 안 나옴
        long deleted = insulin(access, "MEAL", "LUNCH", "3", "2026-10-08T12:00:00+09:00");
        mvc.perform(delete("/api/insulin-logs/" + deleted).cookie(access)).andExpect(status().isOk());
        insulin(other, "MEAL", "DINNER", "8", "2026-10-06T18:00:00+09:00");                  // 남의 기록 → 안 나옴
        mvc.perform(patch("/api/insulin-logs/" + dinner).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"units\":7}"))
                .andExpect(status().isOk());

        report(access, visitId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.from").value("2026-10-05"))
                .andExpect(jsonPath("$.data.summary.measured").value(1))   // 인슐린은 측정 수에 안 셈
                .andExpect(jsonPath("$.data.insulinLogs", hasSize(2)))
                .andExpect(jsonPath("$.data.insulinLogs[0].insulinLogId").value(dinner))
                .andExpect(jsonPath("$.data.insulinLogs[0].insulinType").value("MEAL"))
                .andExpect(jsonPath("$.data.insulinLogs[0].mealSlot").value("DINNER"))
                .andExpect(jsonPath("$.data.insulinLogs[0].units").value(7.0))
                .andExpect(jsonPath("$.data.insulinLogs[0].edited").value(true))
                .andExpect(jsonPath("$.data.insulinLogs[1].insulinLogId").value(bedtime))
                .andExpect(jsonPath("$.data.insulinLogs[1].mealSlot").value(nullValue()))
                .andExpect(jsonPath("$.data.insulinLogs[1].units").value(10.5))
                .andExpect(jsonPath("$.data.insulinLogs[1].edited").value(false));

        // 기간 직접 저장본도 같은 계산을 거쳐서 인슐린이 나옴
        long id = saveAndGetId(access, custom("2026-10-06", "2026-10-06", careSiteId), 201);
        savedReport(access, id)
                .andExpect(jsonPath("$.data.insulinLogs", hasSize(1)))
                .andExpect(jsonPath("$.data.insulinLogs[0].insulinLogId").value(dinner));
    }

    @Test
    void 인슐린은_진료_전날_23시59분까지_들어가고_진료_당일_0시부터는_빠진다() throws Exception {
        reading(access, 110, "FASTING", "FASTING", "2026-10-05T08:00:00+09:00");
        long lastNight = insulin(access, "BEDTIME", null, "10", "2026-10-13T23:59:00+09:00");   // 진료 전날 마지막 → 들어감
        insulin(access, "BEDTIME", null, "11", "2026-10-14T00:00:00+09:00");                    // 진료 당일 0시 → 빠짐 (UTC로는 전날)

        report(access, visitId)
                .andExpect(jsonPath("$.data.to").value("2026-10-13"))
                .andExpect(jsonPath("$.data.insulinLogs", hasSize(1)))
                .andExpect(jsonPath("$.data.insulinLogs[0].insulinLogId").value(lastNight));
    }

    @Test
    void 기간_직접_리포트는_저장한_기간과_병원으로_다시_계산한다() throws Exception {
        reading(access, 90, "FASTING", "FASTING", "2026-10-01T08:00:00+09:00");   // 기간 앞
        reading(access, 91, "FASTING", "FASTING", "2026-10-05T08:00:00+09:00");
        long id = saveAndGetId(access, custom("2026-10-02", "2026-10-08", careSiteId), 201);
        reading(access, 92, "FASTING", "FASTING", "2026-10-06T08:00:00+09:00");   // 저장 뒤에 적은 기록도 들어감

        savedReport(access, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("CUSTOM"))
                .andExpect(jsonPath("$.data.from").value("2026-10-02"))
                .andExpect(jsonPath("$.data.to").value("2026-10-08"))
                .andExpect(jsonPath("$.data.visitId").value(nullValue()))
                .andExpect(jsonPath("$.data.visitDate").value(nullValue()))
                .andExpect(jsonPath("$.data.questionCount").value(nullValue()))
                .andExpect(jsonPath("$.data.careSite.name").value("당당산부인과"))
                .andExpect(jsonPath("$.data.summary.measured").value(2))
                .andExpect(jsonPath("$.data.readings[0].value").value(91));
    }

    @Test
    void 진료용_저장본은_진료_리포트_조회와_똑같이_지금_진료_일정으로_계산한다() throws Exception {
        createVisit(access, "2026-10-01T09:00:00+09:00");   // 앞 진료
        question(visitId, "공복 수치가 괜찮은지");
        reading(access, 91, "FASTING", "FASTING", "2026-10-05T08:00:00+09:00");
        long id = saveAndGetId(access, visit(visitId), 201);

        savedReport(access, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("VISIT"))
                .andExpect(jsonPath("$.data.from").value("2026-10-01"))
                .andExpect(jsonPath("$.data.to").value("2026-10-13"))
                .andExpect(jsonPath("$.data.visitId").value(visitId))
                .andExpect(jsonPath("$.data.visitDate").value("2026-10-14"))
                .andExpect(jsonPath("$.data.careSite").value(nullValue()))
                .andExpect(jsonPath("$.data.questionCount").value(1))
                .andExpect(jsonPath("$.data.summary.measured").value(1));

        // 저장 뒤 일정 날짜·병원을 고치면 저장본도 진료 리포트 조회와 같이 바뀜
        mvc.perform(patch("/api/visits/" + visitId).cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content("{\"visitAt\":\"2026-10-08T10:00:00+09:00\",\"careSiteId\":" + careSiteId + "}"))
                .andExpect(status().isOk());
        String fromVisit = report(access, visitId).andReturn().getResponse().getContentAsString();
        String fromSaved = savedReport(access, id).andReturn().getResponse().getContentAsString();
        assertThat((Object) JsonPath.read(fromSaved, "$.data")).isEqualTo(JsonPath.read(fromVisit, "$.data"));
        savedReport(access, id)
                .andExpect(jsonPath("$.data.to").value("2026-10-07"))
                .andExpect(jsonPath("$.data.careSite.careSiteId").value(careSiteId));

        // 날짜를 미정으로 바꾸면 진료 리포트 조회와 같이 400
        mvc.perform(patch("/api/visits/" + visitId).cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content("{\"visitAt\":null}")).andExpect(status().isOk());
        savedReport(access, id)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40003"));
    }

    @Test
    void 남의_리포트나_없는_리포트나_일정을_지운_진료용_리포트는_404() throws Exception {
        long others = saveAndGetId(other, custom("2026-10-01", "2026-10-14", null), 201);
        savedReport(access, others)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40404"));
        savedReport(access, others + 1000).andExpect(status().isNotFound());

        long id = saveAndGetId(access, visit(visitId), 201);
        mvc.perform(delete("/api/visits/" + visitId).cookie(access)).andExpect(status().isOk());
        savedReport(access, id)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40404"));
    }

    // ---------- 지난 리포트 목록 ----------

    @Test
    void 목록은_최근_저장_순이고_카드_숫자를_다시_계산한다() throws Exception {
        criteria(access, "{\"fastingTarget\":95,\"effectiveFrom\":\"2026-09-01\"}");
        reading(access, 90, "FASTING", "FASTING", "2026-10-02T08:00:00+09:00");    // 안
        reading(access, 100, "FASTING", "FASTING", "2026-10-03T08:00:00+09:00");   // 밖
        reading(access, 91, "FASTING", "FASTING", "2026-10-10T08:00:00+09:00");    // 안
        long secondCareSite = createCareSite(access);
        long visitAtSecond = createVisitAt(access, "2026-10-14T10:00:00+09:00", secondCareSite);

        long custom = saveAndGetId(access, custom("2026-10-01", "2026-10-05", careSiteId), 201);
        long visitReport = saveAndGetId(access, visit(visitAtSecond), 201);
        long beforeCriteria = saveAndGetId(access, custom("2026-08-01", "2026-08-05", null), 201);

        list(access, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(3)))
                .andExpect(jsonPath("$.data.hasNext").value(false))
                .andExpect(jsonPath("$.data.items[0].id").value(beforeCriteria))
                .andExpect(jsonPath("$.data.items[0].kind").value("CUSTOM"))
                .andExpect(jsonPath("$.data.items[0].careSiteId").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].summary.measured").value(0))
                .andExpect(jsonPath("$.data.items[0].summary.inTargetRate").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].summary.compared").value(false))
                .andExpect(jsonPath("$.data.items[1].id").value(visitReport))
                .andExpect(jsonPath("$.data.items[1].kind").value("VISIT"))
                .andExpect(jsonPath("$.data.items[1].visitId").value(visitAtSecond))
                .andExpect(jsonPath("$.data.items[1].visitDate").value("2026-10-14"))
                .andExpect(jsonPath("$.data.items[1].from").value("2026-10-02"))   // 앞 진료가 없어서 첫 기록일부터
                .andExpect(jsonPath("$.data.items[1].to").value("2026-10-13"))
                .andExpect(jsonPath("$.data.items[1].careSiteId").value(secondCareSite))
                .andExpect(jsonPath("$.data.items[1].summary.measured").value(3))
                .andExpect(jsonPath("$.data.items[1].summary.outOfTarget").value(1))
                .andExpect(jsonPath("$.data.items[1].summary.inTargetRate").value(0.67))
                .andExpect(jsonPath("$.data.items[2].id").value(custom))
                .andExpect(jsonPath("$.data.items[2].from").value("2026-10-01"))
                .andExpect(jsonPath("$.data.items[2].to").value("2026-10-05"))
                .andExpect(jsonPath("$.data.items[2].visitId").value(nullValue()))
                .andExpect(jsonPath("$.data.items[2].visitDate").value(nullValue()))
                .andExpect(jsonPath("$.data.items[2].careSiteName").value("당당산부인과"))
                .andExpect(jsonPath("$.data.items[2].summary.measured").value(2))
                .andExpect(jsonPath("$.data.items[2].summary.inTargetRate").value(0.5))
                .andExpect(jsonPath("$.data.items[2].summary.compared").value(true))
                .andExpect(jsonPath("$.data.items[2].createdAt").exists());

        // 병원으로 거르기
        list(access, "?careSiteId=" + careSiteId)
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(custom));
        list(access, "?careSiteId=" + secondCareSite)
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(visitReport));

        // 진료 일정 병원을 바꾸면 진료용 리포트도 그 병원으로 거름
        mvc.perform(patch("/api/visits/" + visitAtSecond).cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content("{\"careSiteId\":" + careSiteId + "}")).andExpect(status().isOk());
        list(access, "?careSiteId=" + secondCareSite).andExpect(jsonPath("$.data.items", hasSize(0)));
        list(access, "?careSiteId=" + careSiteId)
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].id").value(visitReport))
                .andExpect(jsonPath("$.data.items[0].careSiteName").value("당당산부인과"));
    }

    @Test
    void 진료_날짜를_미정으로_바꾼_진료용은_기간과_숫자_없이_나온다() throws Exception {
        long id = saveAndGetId(access, visit(visitId), 201);
        mvc.perform(patch("/api/visits/" + visitId).cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content("{\"visitAt\":null}")).andExpect(status().isOk());
        list(access, "")
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(id))
                .andExpect(jsonPath("$.data.items[0].from").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].to").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].visitDate").value(nullValue()))
                .andExpect(jsonPath("$.data.items[0].summary").value(nullValue()));
    }

    @Test
    void 목록은_페이지로_나뉜다() throws Exception {
        long first = saveAndGetId(access, custom("2026-10-01", "2026-10-01", null), 201);
        long second = saveAndGetId(access, custom("2026-10-02", "2026-10-02", null), 201);
        long third = saveAndGetId(access, custom("2026-10-03", "2026-10-03", null), 201);
        list(access, "?size=2&page=0")   // 최근 저장분 먼저
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].id").value(third))
                .andExpect(jsonPath("$.data.items[1].id").value(second))
                .andExpect(jsonPath("$.data.page").value(0))
                .andExpect(jsonPath("$.data.size").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(true));
        list(access, "?size=2&page=1")
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(first))
                .andExpect(jsonPath("$.data.hasNext").value(false));
    }

    @Test
    void 목록은_전체_개수와_쪽_수를_준다() throws Exception {
        saveAndGetId(access, custom("2026-10-01", "2026-10-01", null), 201);
        saveAndGetId(access, custom("2026-10-02", "2026-10-02", null), 201);
        saveAndGetId(access, custom("2026-10-03", "2026-10-03", null), 201);
        list(access, "?size=2&page=1")
                .andExpect(jsonPath("$.data.totalCount").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2));
        list(access, "?size=1")   // 보관함 「리포트 n장」은 size=1로 개수만
                .andExpect(jsonPath("$.data.totalCount").value(3));
    }

    @Test
    void until을_주면_그날까지의_리포트만_진료용은_진료_날짜_기간_직접은_끝_날짜로_거른다() throws Exception {
        long visitReport = saveAndGetId(access, visit(visitId), 201);                                     // 진료 10/14
        long lateNight = saveAndGetId(access, visit(createVisitAt(access, "2026-10-20T23:30:00+09:00", careSiteId)), 201);
        saveAndGetId(access, visit(createVisitAt(access, "2026-10-21T00:30:00+09:00", careSiteId)), 201);   // 한국 10/21 (UTC로는 10/20) → 빠짐
        long undated = createVisitAt(access, "2026-10-18T10:00:00+09:00", careSiteId);
        saveAndGetId(access, visit(undated), 201);
        mvc.perform(patch("/api/visits/" + undated).cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"visitAt\":null}"))
                .andExpect(status().isOk());                                                                  // 날짜 미정으로 → 빠짐
        long customIn = saveAndGetId(access, custom("2026-10-10", "2026-10-20", null), 201);              // 끝 날짜 10/20 → 들어감
        saveAndGetId(access, custom("2026-10-15", "2026-10-21", null), 201);                               // 끝 날짜 10/21 → 빠짐

        list(access, "?until=2026-10-20&size=4")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalCount").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(1))
                .andExpect(jsonPath("$.data.items[*].id",
                        org.hamcrest.Matchers.containsInAnyOrder((int) visitReport, (int) lateNight, (int) customIn)));
        list(access, "?until=2026-10-20&size=2")
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(true));
        list(access, "")   // until이 없으면 지금처럼 전부 (C-24)
                .andExpect(jsonPath("$.data.totalCount").value(6));
    }

    @Test
    void careSiteId와_until을_같이_주면_두_조건을_다_맞춘_것만_세고_totalCount가_items와_같다() throws Exception {
        long otherSite = createCareSite(access);
        long visitReport = saveAndGetId(access, visit(createVisitAt(access, "2026-10-14T10:00:00+09:00", careSiteId)), 201);   // 이 병원, 진료 10/14 → 들어감
        saveAndGetId(access, visit(visitId), 201);                                                              // 병원 없는 진료 → 빠짐
        saveAndGetId(access, visit(createVisitAt(access, "2026-10-25T10:00:00+09:00", careSiteId)), 201);       // 이 병원인데 until 뒤 → 빠짐
        saveAndGetId(access, visit(createVisitAt(access, "2026-10-15T10:00:00+09:00", otherSite)), 201);        // until 안인데 다른 병원 → 빠짐
        long customIn = saveAndGetId(access, custom("2026-10-01", "2026-10-20", careSiteId), 201);          // 이 병원, 끝 10/20 → 들어감
        saveAndGetId(access, custom("2026-10-01", "2026-10-20", otherSite), 201);                              // 다른 병원 → 빠짐
        saveAndGetId(access, custom("2026-10-01", "2026-10-21", careSiteId), 201);                             // 끝 10/21 → 빠짐

        list(access, "?careSiteId=" + careSiteId + "&until=2026-10-20")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.totalCount").value(2))   // 목록 쿼리와 count 쿼리의 where절이 같은지
                .andExpect(jsonPath("$.data.totalPages").value(1))
                .andExpect(jsonPath("$.data.items[*].id",
                        org.hamcrest.Matchers.containsInAnyOrder((int) visitReport, (int) customIn)));
    }

    @Test
    void until_형식이_틀리면_400() throws Exception {
        list(access, "?until=2026/10/20")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        list(access, "?until=1999-12-31").andExpect(status().isBadRequest());
    }

    @Test
    void 남의_리포트와_일정을_지운_진료용_리포트는_목록에_없고_지운_병원은_이름만_빠진다() throws Exception {
        saveAndGetId(other, custom("2026-10-01", "2026-10-14", null), 201);
        long custom = saveAndGetId(access, custom("2026-10-01", "2026-10-14", careSiteId), 201);
        saveAndGetId(access, visit(visitId), 201);

        mvc.perform(delete("/api/visits/" + visitId).cookie(access)).andExpect(status().isOk());
        mvc.perform(delete("/api/care-sites/" + careSiteId).cookie(access)).andExpect(status().isOk());

        list(access, "")
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].id").value(custom))
                .andExpect(jsonPath("$.data.items[0].careSiteId").value(careSiteId))
                .andExpect(jsonPath("$.data.items[0].careSiteName").value(nullValue()));
    }

    @Test
    void 목록이_비었으면_빈_배열이고_page_size가_범위_밖이면_400() throws Exception {
        list(access, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.hasNext").value(false));
        list(access, "?page=-1").andExpect(status().isBadRequest()).andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        list(access, "?size=0").andExpect(status().isBadRequest());
        list(access, "?size=101").andExpect(status().isBadRequest());
        list(access, "?careSiteId=abc").andExpect(status().isBadRequest());
    }

    // ---------- 도우미 ----------

    private ResultActions list(Cookie who, String query) throws Exception {
        return mvc.perform(get("/api/visit-reports" + query).cookie(who));
    }

    private ResultActions savedReport(Cookie who, long reportId) throws Exception {
        return mvc.perform(get("/api/visit-reports/" + reportId).cookie(who));
    }

    private ResultActions report(Cookie who, long visit) throws Exception {
        return mvc.perform(get("/api/visits/" + visit + "/report").cookie(who));
    }

    private void criteria(Cookie who, String json) throws Exception {
        mvc.perform(post("/api/criteria-versions").cookie(who).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated());
    }

    private long reading(Cookie who, int value, String type, String slot, String measuredAt) throws Exception {
        String body = mvc.perform(post("/api/readings").cookie(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":" + value + ",\"measuredAt\":\"" + measuredAt + "\",\"readingType\":\"" + type + "\""
                                + (slot == null ? "" : ",\"slot\":\"" + slot + "\"") + "}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.readingId")).longValue();
    }

    // 식사와 음식 항목을 바로 DB에 심고 meal id를 돌려줌 (리포트 식단 검증용)
    private long seedMeal(String email, String mealSlot, String startedAt, String... foods) {
        Long mealId = jdbc.queryForObject(
                "INSERT INTO meals (user_id, meal_slot, started_at, started_offline) VALUES (?, ?, ?::timestamptz, false) RETURNING id",
                Long.class, userId(email), mealSlot, startedAt);
        for (String f : foods) {
            jdbc.update("INSERT INTO meal_items (meal_id, name, servings, unit, nutrition_source) "
                    + "VALUES (?, ?, 1, 'g', 'USER')", mealId, f);
        }
        return mealId;
    }

    // mealSlot이 null이면 칸을 아예 안 보냄 (자기 전)
    private long insulin(Cookie who, String type, String mealSlot, String units, String takenAt) throws Exception {
        String body = mvc.perform(post("/api/insulin-logs").cookie(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"insulinType\":\"" + type + "\""
                                + (mealSlot == null ? "" : ",\"mealSlot\":\"" + mealSlot + "\"")
                                + ",\"units\":" + units + ",\"takenAt\":\"" + takenAt + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.insulinLogId")).longValue();
    }

    private void reminder(long userId, String slot, String scheduledAt, String status) {
        jdbc.update("INSERT INTO reminders (user_id, slot, scheduled_at, status) VALUES (?, ?, ?, ?)",
                userId, slot, Timestamp.from(OffsetDateTime.parse(scheduledAt).toInstant()), status);
    }

    private long meal(long userId, String startedAt) {
        return jdbc.queryForObject("INSERT INTO meals (user_id, meal_slot, started_at) VALUES (?, 'LUNCH', ?) RETURNING id",
                Long.class, userId, at(startedAt));
    }

    private void postMealReading(int value, String measuredAt, long mealId) throws Exception {
        mvc.perform(post("/api/readings").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"value\":" + value + ",\"measuredAt\":\"" + measuredAt + "\","
                                + "\"readingType\":\"POST_MEAL\",\"slot\":\"LUNCH_AFTER\",\"mealId\":" + mealId + "}"))
                .andExpect(status().isCreated());
    }

    private static Timestamp at(String time) {
        return Timestamp.from(OffsetDateTime.parse(time).toInstant());
    }

    private void question(long visit, String content) throws Exception {
        mvc.perform(post("/api/visits/" + visit + "/questions").cookie(access).contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"" + content + "\"}")).andExpect(status().isCreated());
    }

    private long userId(String email) {
        return jdbc.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
    }

    private long createVisitWithoutDate(Cookie who) throws Exception {
        String body = mvc.perform(post("/api/visits").cookie(who).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.visitId")).longValue();
    }

    private static String custom(String from, String to, Long careSiteId) {
        return "{\"kind\":\"CUSTOM\",\"from\":\"" + from + "\",\"to\":\"" + to + "\""
                + (careSiteId != null ? ",\"careSiteId\":" + careSiteId : "") + "}";
    }

    private static String visit(long visitId) {
        return "{\"kind\":\"VISIT\",\"visitId\":" + visitId + "}";
    }

    private long createVisitAt(Cookie who, String visitAt, long careSiteId) throws Exception {
        String body = mvc.perform(post("/api/visits").cookie(who)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"visitAt\":\"" + visitAt + "\",\"careSiteId\":" + careSiteId + "}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.visitId")).longValue();
    }

    private ResultActions save(Cookie who, String json) throws Exception {
        return mvc.perform(post("/api/visit-reports").cookie(who).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private long saveAndGetId(Cookie who, String json, int expectedStatus) throws Exception {
        String body = save(who, json).andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.code").value(expectedStatus))
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.id")).longValue();
    }

    private Cookie signupAndLogin(String email) throws Exception {
        grantSensitive(jdbc,
                userRepository.save(User.ofEmail(email, "테스트", passwordEncoder.encode("abcd1234"), Instant.now())));
        return mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"abcd1234\"}"))
                .andReturn().getResponse().getCookie("ACCESS_TOKEN");
    }

    private long createCareSite(Cookie who) throws Exception {
        String body = mvc.perform(post("/api/care-sites").cookie(who)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"당당산부인과\",\"department\":\"OBGYN\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.careSiteId")).longValue();
    }

    private long createVisit(Cookie who, String visitAt) throws Exception {
        String body = mvc.perform(post("/api/visits").cookie(who)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"visitAt\":\"" + visitAt + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.visitId")).longValue();
    }
}
