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

import java.time.Instant;

import static com.dangdang.support.TestConsents.grantSensitive;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 진료 메모 흐름 테스트
@SpringBootTest
@AutoConfigureMockMvc
class VisitNoteFlowTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    Cookie access;   // 지수(주인공)
    Cookie other;    // 남의 일정 확인용 다른 사용자
    long visitId;

    @BeforeEach
    void setUp() throws Exception {
        access = signupAndLogin("jisu@x.com");
        other = signupAndLogin("minho@x.com");
        visitId = createVisit(access);
    }

    @AfterEach
    void clean() { // users를 지우면 visits·visit_notes도 같이 지워짐 (ON DELETE CASCADE)
        jdbc.update("DELETE FROM users");
        redis.getConnectionFactory().getConnection().serverCommands().flushDb();
    }

    @Test
    void 메모를_적은_그대로_저장한다() throws Exception {
        String content = "  공복 95 넘으면 연락하래요.\\n다음 진료 2주 뒤  ";
        add(access, visitId, "{\"content\":\"" + content + "\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.noteId").exists())
                .andExpect(jsonPath("$.data.content").value("  공복 95 넘으면 연락하래요.\n다음 진료 2주 뒤  "))   // 공백·줄바꿈 그대로
                .andExpect(jsonPath("$.data.createdAt").exists())
                .andExpect(jsonPath("$.data.updatedAt").exists());
    }

    @Test
    void 조회는_먼저_쓴_순이고_일정_상세에도_나온다() throws Exception {
        long first = addAndGetId("{\"content\":\"첫 메모\"}");
        long second = addAndGetId("{\"content\":\"둘째 메모\"}");

        list(access, visitId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].noteId").value(contains((int) first, (int) second)));
        mvc.perform(get("/api/visits/" + visitId).cookie(access))
                .andExpect(jsonPath("$.data.notes", hasSize(2)))
                .andExpect(jsonPath("$.data.notes[0].content").value("첫 메모"));
    }

    @Test
    void 메모를_고치면_내용이_통째로_바뀐다() throws Exception {
        long note = addAndGetId("{\"content\":\"처음 내용\"}");

        update(access, visitId, note, "{\"content\":\"고친 내용\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.noteId").value(note))
                .andExpect(jsonPath("$.data.content").value("고친 내용"));
        list(access, visitId).andExpect(jsonPath("$.data[0].content").value("고친 내용"));
    }

    @Test
    void 내용이_비었거나_너무_길면_400() throws Exception {
        add(access, visitId, "{\"content\":\"  \"}").andExpect(status().isBadRequest());
        add(access, visitId, "{}").andExpect(status().isBadRequest());
        add(access, visitId, "{\"content\":\"" + "가".repeat(5001) + "\"}").andExpect(status().isBadRequest());
        add(access, visitId, "{\"content\":\"" + "가".repeat(5000) + "\"}").andExpect(status().isCreated());

        long note = addAndGetId("{\"content\":\"메모\"}");
        update(access, visitId, note, "{\"content\":\"\"}").andExpect(status().isBadRequest());
    }

    @Test
    void 전각_공백만_있으면_400() throws Exception {
        add(access, visitId, "{\"content\":\"　　\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("메모를 입력해 주세요."));
        long note = addAndGetId("{\"content\":\"메모\"}");
        update(access, visitId, note, "{\"content\":\"　\"}").andExpect(status().isBadRequest());
    }

    @Test
    void 다른_일정의_메모는_못_고친다() throws Exception {
        long note = addAndGetId("{\"content\":\"메모\"}");
        long anotherVisit = createVisit(access);

        update(access, anotherVisit, note, "{\"content\":\"고침\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40403"));
        update(access, visitId, 999999999L, "{\"content\":\"고침\"}").andExpect(status().isNotFound());
    }

    @Test
    void 남의_일정이나_지운_일정이면_404() throws Exception {
        long othersVisit = createVisit(other);
        list(access, othersVisit)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40401"));
        add(access, othersVisit, "{\"content\":\"메모\"}").andExpect(status().isNotFound());

        long note = addAndGetId("{\"content\":\"메모\"}");
        update(other, visitId, note, "{\"content\":\"남이 고침\"}").andExpect(status().isNotFound());

        mvc.perform(delete("/api/visits/" + visitId).cookie(access)).andExpect(status().isOk());
        list(access, visitId).andExpect(status().isNotFound());
        update(access, visitId, note, "{\"content\":\"고침\"}").andExpect(status().isNotFound());
    }

    // ---------- 내 진료 메모 모아 보기 ----------

    @Test
    void 모아보기는_최신순이고_병원이름_진료일을_담고_지운일정_남의것은_빠진다() throws Exception {
        long careSite = createCareSite(access, "A병원", "OBGYN");
        long visitA = createVisitWith(access, careSite, "2026-03-10T01:00:00+09:00");   // 병원·날짜 있음
        long first = addNote(access, visitA, "첫 메모");
        long second = addNote(access, visitA, "둘째 메모");
        long third = addNote(access, visitId, "날짜·병원 없는 메모");   // visitId = {}로 만든 일정 (미정·병원 없음)
        // 첫 메모에만 AI 정리 결과가 있는 상태 (목록의 'AI 정리' 배지 검증용)
        jdbc.update("UPDATE visit_notes SET ai_extract = CAST(? AS jsonb) WHERE id = ?", "{\"summary\":\"정리\"}", first);

        // 지운 일정의 메모는 빠짐
        long toDelete = createVisit(access);
        addNote(access, toDelete, "지워질 일정 메모");
        mvc.perform(delete("/api/visits/" + toDelete).cookie(access)).andExpect(status().isOk());
        // 남의 메모도 빠짐
        long othersVisit = createVisit(other);
        addNote(other, othersVisit, "남의 메모");

        String body = mvc.perform(get("/api/me/visit-notes").cookie(access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(3)))
                .andExpect(jsonPath("$.data.hasNext").value(false))
                // 만든 시각 최신순: 셋째 → 둘째 → 첫째
                .andExpect(jsonPath("$.data.items[*].noteId").value(contains((int) third, (int) second, (int) first)))
                .andExpect(jsonPath("$.data.items[0].content").value("날짜·병원 없는 메모"))
                .andExpect(jsonPath("$.data.items[0].visitId").value((int) visitId))
                .andExpect(jsonPath("$.data.items[0].visitDate").doesNotExist())      // 날짜 미정
                .andExpect(jsonPath("$.data.items[0].careSiteName").doesNotExist())   // 병원 안 고름
                .andExpect(jsonPath("$.data.items[0].aiExtract").value(false))        // 정리 안 함
                .andExpect(jsonPath("$.data.items[2].content").value("첫 메모"))
                .andExpect(jsonPath("$.data.items[2].visitId").value((int) visitA))
                .andExpect(jsonPath("$.data.items[2].visitDate").value("2026-03-10"))
                .andExpect(jsonPath("$.data.items[2].careSiteName").value("A병원"))
                .andExpect(jsonPath("$.data.items[2].aiExtract").value(true))         // 첫 메모만 AI 정리 있음
                .andReturn().getResponse().getContentAsString();
        // 지운 일정·남의 메모는 안 들어옴
        assertThat(body).doesNotContain("지워질 일정 메모").doesNotContain("남의 메모");
    }

    @Test
    void 모아보기_커서로_다음_페이지를_받고_커서를_하나만_보내면_400() throws Exception {
        long first = addNote(access, visitId, "첫 메모");
        long second = addNote(access, visitId, "둘째 메모");

        // size=1 → 최신(둘째)만, 다음 페이지 있음
        String page1 = mvc.perform(get("/api/me/visit-notes").cookie(access).param("size", "1"))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].noteId").value((int) second))
                .andExpect(jsonPath("$.data.hasNext").value(true))
                .andReturn().getResponse().getContentAsString();
        String cursorAt = JsonPath.read(page1, "$.data.nextCursorAt");
        int cursorId = JsonPath.read(page1, "$.data.nextCursorId");

        // 받은 커서로 다음 페이지 → 첫째
        mvc.perform(get("/api/me/visit-notes").cookie(access).param("size", "1")
                        .param("cursorAt", cursorAt).param("cursorId", String.valueOf(cursorId)))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].noteId").value((int) first))
                .andExpect(jsonPath("$.data.hasNext").value(false));

        // 커서를 하나만 보내면 400
        mvc.perform(get("/api/me/visit-notes").cookie(access).param("cursorId", "5"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("VISIT_40004"));
    }

    // ---------- 도우미 ----------

    private Cookie signupAndLogin(String email) throws Exception {
        grantSensitive(jdbc,
                userRepository.save(User.ofEmail(email, "테스트", passwordEncoder.encode("abcd1234"), Instant.now())));
        return mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"abcd1234\"}"))
                .andReturn().getResponse().getCookie("ACCESS_TOKEN");
    }

    private long createVisit(Cookie who) throws Exception {
        String body = mvc.perform(post("/api/visits").cookie(who)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.visitId")).longValue();
    }

    private long createCareSite(Cookie who, String name, String department) throws Exception {
        String body = mvc.perform(post("/api/care-sites").cookie(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"department\":\"" + department + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.careSiteId")).longValue();
    }

    private long createVisitWith(Cookie who, long careSiteId, String visitAtIso) throws Exception {
        String body = mvc.perform(post("/api/visits").cookie(who).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"careSiteId\":" + careSiteId + ",\"visitAt\":\"" + visitAtIso + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.visitId")).longValue();
    }

    private long addNote(Cookie who, long visit, String content) throws Exception {
        String body = add(who, visit, "{\"content\":\"" + content + "\"}")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.noteId")).longValue();
    }

    private ResultActions add(Cookie who, long visit, String json) throws Exception {
        return mvc.perform(post("/api/visits/" + visit + "/notes").cookie(who)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private long addAndGetId(String json) throws Exception {
        String body = add(access, visitId, json).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.noteId")).longValue();
    }

    private ResultActions list(Cookie who, long visit) throws Exception {
        return mvc.perform(get("/api/visits/" + visit + "/notes").cookie(who));
    }

    private ResultActions update(Cookie who, long visit, long note, String json) throws Exception {
        return mvc.perform(patch("/api/visits/" + visit + "/notes/" + note).cookie(who)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }
}
