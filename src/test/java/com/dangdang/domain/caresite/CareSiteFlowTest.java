package com.dangdang.domain.caresite;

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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.dangdang.support.TestConsents.grantSensitive;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class CareSiteFlowTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    Cookie access;   // 지수(주인공)
    Cookie other;    // 남의 병원 확인용 다른 사용자

    @BeforeEach
    void loginFirst() throws Exception {
        access = signupAndLogin("jisu@x.com");
        other = signupAndLogin("minho@x.com");
    }

    @AfterEach
    void clean() { // users를 지우면 care_sites도 같이 지워짐 (ON DELETE CASCADE)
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

    // 등록하고 careSiteId 돌려줌 (201 기대)
    private long create(Cookie who, String json) throws Exception {
        String body = mvc.perform(post("/api/care-sites").cookie(who)
                        .contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(body, "$.data.careSiteId")).longValue();
    }

    private static String site(String name, String department) {
        return "{\"name\":\"" + name + "\",\"department\":\"" + department + "\"}";
    }

    private static String primarySite(String name, String department) {
        return "{\"name\":\"" + name + "\",\"department\":\"" + department + "\",\"primary\":true}";
    }

    // 지금 대표 병원 id 목록 (대표는 하나여야 함)
    private List<Long> primaryIds() {
        return jdbc.queryForList(
                "SELECT id FROM care_sites WHERE is_primary AND deleted_at IS NULL", Long.class);
    }

    // ---------- 등록 ----------

    @Test
    void 병원을_등록하면_201이고_대표는_기본_false_순서는_맨_뒤() throws Exception {
        create(access, site("A산부인과", "OBGYN"));
        mvc.perform(post("/api/care-sites").cookie(access).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"B내과\",\"department\":\"ENDO\",\"address\":\"서울시\","
                                + "\"phone\":\"02-123-4567\",\"roleNote\":\"혈당 관리\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value("B내과"))
                .andExpect(jsonPath("$.data.department").value("ENDO"))
                .andExpect(jsonPath("$.data.phone").value("02-123-4567"))
                .andExpect(jsonPath("$.data.primary").value(false))
                .andExpect(jsonPath("$.data.sortOrder").value(1))
                .andExpect(jsonPath("$.data.hiraCode").doesNotExist());
    }

    @Test
    void 등록할_때_빈_문자열로_보낸_칸은_안_보낸_것처럼_null() throws Exception {
        long id = create(access, "{\"name\":\"A산부인과\",\"department\":\"OBGYN\","
                + "\"hiraCode\":\"\",\"address\":\"\",\"phone\":\"  \",\"roleNote\":\"\"}");
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT hira_code, address, phone, role_note FROM care_sites WHERE id = ?", id);
        assertThat(row.values()).containsOnlyNulls();
    }

    @Test
    void 이름이_없거나_진료과가_없거나_길이를_넘으면_400() throws Exception {
        for (String body : List.of(
                "{\"department\":\"OBGYN\"}",
                "{\"name\":\"  \",\"department\":\"OBGYN\"}",
                "{\"name\":\"A병원\"}",
                "{\"name\":\"A병원\",\"department\":\"DENTIST\"}",
                site("가".repeat(51), "OBGYN"),
                "{\"name\":\"A병원\",\"department\":\"ETC\",\"roleNote\":\"" + "가".repeat(31) + "\"}")) {
            mvc.perform(post("/api/care-sites").cookie(access)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        }
    }

    @Test
    void 토큰이_없으면_401() throws Exception {
        mvc.perform(get("/api/care-sites")).andExpect(status().isUnauthorized());
    }

    // ---------- 대표 병원 ----------

    @Test
    void 새_병원을_대표로_등록하면_원래_대표는_풀린다() throws Exception {
        long first = create(access, primarySite("A산부인과", "OBGYN"));
        long second = create(access, primarySite("B내과", "ENDO"));
        assertThat(primaryIds()).containsExactly(second);
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void 수정으로_대표를_바꾸면_원래_대표는_풀리고_false면_해제된다() throws Exception {
        long first = create(access, primarySite("A산부인과", "OBGYN"));
        long second = create(access, site("B내과", "ENDO"));

        mvc.perform(patch("/api/care-sites/" + second).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"primary\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.primary").value(true));
        assertThat(primaryIds()).containsExactly(second);

        mvc.perform(patch("/api/care-sites/" + second).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"primary\":false}"))
                .andExpect(jsonPath("$.data.primary").value(false));
        assertThat(primaryIds()).isEmpty();
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void 다른_사람의_대표_병원은_건드리지_않는다() throws Exception {
        long others = create(other, primarySite("C병원", "OBGYN"));
        long mine = create(access, primarySite("A산부인과", "OBGYN"));
        assertThat(primaryIds()).containsExactlyInAnyOrder(others, mine);
    }

    @Test
    void 대표_지정_요청이_동시에_여러_개_와도_모두_성공하고_대표는_하나() throws Exception {
        for (int round = 0; round < 5; round++) {
            long a = create(access, site("A산부인과" + round, "OBGYN"));
            long b = create(access, site("B내과" + round, "ENDO"));
            String newPrimary = primarySite("C병원" + round, "ETC");
            // 하나는 수정으로 대표 지정, 하나는 새 병원을 대표로 등록 -> 동시에 출발
            List<Integer> statuses = runTogether(
                    () -> mvc.perform(patch("/api/care-sites/" + a).cookie(access)
                                    .contentType(MediaType.APPLICATION_JSON).content("{\"primary\":true}"))
                            .andReturn().getResponse().getStatus(),
                    () -> mvc.perform(patch("/api/care-sites/" + b).cookie(access)
                                    .contentType(MediaType.APPLICATION_JSON).content("{\"primary\":true}"))
                            .andReturn().getResponse().getStatus(),
                    () -> mvc.perform(post("/api/care-sites").cookie(access)
                                    .contentType(MediaType.APPLICATION_JSON).content(newPrimary))
                            .andReturn().getResponse().getStatus());
            assertThat(statuses).containsExactly(200, 200, 201);   // 409 없이 줄 서서 처리됨
            assertThat(primaryIds()).hasSize(1);
        }
    }

    // 요청들을 최대한 같은 순간에 보내고 상태 코드를 순서대로 돌려줌
    @SafeVarargs
    private List<Integer> runTogether(Callable<Integer>... requests) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(requests.length);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> futures = new ArrayList<>();
            for (Callable<Integer> request : requests) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return request.call();
                }));
            }
            start.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : futures) {
                statuses.add(f.get(30, TimeUnit.SECONDS));
            }
            return statuses;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void 동시_요청으로_대표가_두_개_되려_하면_DB가_막는다() throws Exception {
        long mine = create(access, primarySite("A산부인과", "OBGYN"));
        Long userId = jdbc.queryForObject("SELECT user_id FROM care_sites WHERE id = ?", Long.class, mine);
        // 코드 검사를 건너뛰고 대표를 하나 더 넣어 봄 (동시 요청이 둘 다 "대표 없음"을 본 상황)
        assertThatThrownBy(() -> jdbc.update(
                "INSERT INTO care_sites (user_id, name, department, is_primary) VALUES (?, 'B병원', 'ENDO', true)",
                userId))
                .isInstanceOf(DataIntegrityViolationException.class);
        // 삭제된 병원은 대표였어도 상관없음
        jdbc.update("INSERT INTO care_sites (user_id, name, department, is_primary, deleted_at) "
                + "VALUES (?, 'C병원', 'ENDO', true, now())", userId);
        assertThat(primaryIds()).containsExactly(mine);
    }

    // ---------- 목록 ----------

    @Test
    void 목록은_대표_먼저_그다음_정렬_순서이고_남의_병원은_안_보인다() throws Exception {
        create(access, "{\"name\":\"뒤\",\"department\":\"ETC\",\"sortOrder\":5}");
        create(access, "{\"name\":\"앞\",\"department\":\"ETC\",\"sortOrder\":0}");
        create(access, "{\"name\":\"대표\",\"department\":\"OBGYN\",\"primary\":true,\"sortOrder\":9}");
        create(other, site("남의병원", "OBGYN"));

        mvc.perform(get("/api/care-sites").cookie(access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)))
                .andExpect(jsonPath("$.data[0].name").value("대표"))
                .andExpect(jsonPath("$.data[1].name").value("앞"))
                .andExpect(jsonPath("$.data[2].name").value("뒤"));
    }

    @Test
    void 병원이_없으면_빈_목록() throws Exception {
        mvc.perform(get("/api/care-sites").cookie(access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void 목록의_nextVisitAt는_다가오는_진료_중_가장_빠른_것이고_지난일정_미정_일정없는_병원은_null() throws Exception {
        long withVisits = create(access, "{\"name\":\"다니는병원\",\"department\":\"ENDO\",\"sortOrder\":0}");
        long undecidedOnly = create(access, "{\"name\":\"날짜미정병원\",\"department\":\"OBGYN\",\"sortOrder\":1}");
        create(access, "{\"name\":\"일정없는병원\",\"department\":\"ETC\",\"sortOrder\":2}");
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'jisu@x.com'", Long.class);

        Instant now = Instant.now();
        Instant soon = now.plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        Instant later = now.plus(10, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        visitAt(userId, withVisits, now.minus(7, ChronoUnit.DAYS));   // 지난 일정 → 빠짐
        visitAt(userId, withVisits, later);                           // 다가오지만 더 늦음
        visitAt(userId, withVisits, soon);                            // 가장 빠른 다가오는 일정
        visitAt(userId, undecidedOnly, null);                         // 날짜 미정 → 빠짐

        String body = mvc.perform(get("/api/care-sites").cookie(access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)))
                .andExpect(jsonPath("$.data[1].nextVisitAt").doesNotExist())   // 날짜 미정만 있는 병원
                .andExpect(jsonPath("$.data[2].nextVisitAt").doesNotExist())   // 일정 없는 병원
                .andReturn().getResponse().getContentAsString();
        assertThat(Instant.parse(JsonPath.read(body, "$.data[0].nextVisitAt")))
                .isEqualTo(soon);   // 지난·더 늦은 일정은 빼고 가장 빠른 다가오는 일정
    }

    // ---------- 수정 ----------

    @Test
    void 보낸_칸만_바뀌고_빈_문자열이면_비워진다() throws Exception {
        long id = create(access, "{\"name\":\"A산부인과\",\"department\":\"OBGYN\",\"phone\":\"02-1\",\"address\":\"서울\"}");
        mvc.perform(patch("/api/care-sites/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"A여성병원\",\"address\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("A여성병원"))
                .andExpect(jsonPath("$.data.department").value("OBGYN"))
                .andExpect(jsonPath("$.data.phone").value("02-1"))
                .andExpect(jsonPath("$.data.address").doesNotExist());   // 등록 때 안 보낸 것과 같은 null
        assertThat(jdbc.queryForObject("SELECT address FROM care_sites WHERE id = ?", String.class, id)).isNull();
    }

    @Test
    void 수정_응답에도_nextVisitAt가_담긴다() throws Exception {
        long id = create(access, site("A산부인과", "OBGYN"));
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'jisu@x.com'", Long.class);
        Instant soon = Instant.now().plus(5, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        visitAt(userId, id, soon);

        String body = mvc.perform(patch("/api/care-sites/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"A여성병원\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(Instant.parse(JsonPath.read(body, "$.data.nextVisitAt"))).isEqualTo(soon);
    }

    @Test
    void 바꿀_값이_없으면_400_빈_이름이면_400() throws Exception {
        long id = create(access, site("A산부인과", "OBGYN"));
        mvc.perform(patch("/api/care-sites/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("CARE_SITE_40001"));
        mvc.perform(patch("/api/care-sites/" + id).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
    }

    @Test
    void 남의_병원을_수정하거나_삭제하면_404() throws Exception {
        long others = create(other, site("C병원", "OBGYN"));
        mvc.perform(patch("/api/care-sites/" + others).cookie(access)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"뺏기\"}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("CARE_SITE_40401"));
        mvc.perform(delete("/api/care-sites/" + others).cookie(access))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("CARE_SITE_40401"));
    }

    // ---------- 삭제 ----------

    @Test
    void 삭제하면_목록에서_빠지고_대표도_풀리며_두_번_지우면_404() throws Exception {
        long id = create(access, primarySite("A산부인과", "OBGYN"));
        mvc.perform(delete("/api/care-sites/" + id).cookie(access))
                .andExpect(status().isOk());

        mvc.perform(get("/api/care-sites").cookie(access))
                .andExpect(jsonPath("$.data", hasSize(0)));
        assertThat(primaryIds()).isEmpty();
        // 줄은 남아 있음 (soft delete)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM care_sites WHERE id = ?", Long.class, id))
                .isEqualTo(1L);

        mvc.perform(delete("/api/care-sites/" + id).cookie(access))
                .andExpect(status().isNotFound());
    }

    @Test
    void 병원을_지우면_그_병원의_다가오는_일정과_미정_일정만_질문_메모와_같이_지워진다() throws Exception {
        long site = create(access, site("○○대학교병원", "ENDO"));
        long otherSite = create(access, site("○○산부인과", "OBGYN"));
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'jisu@x.com'", Long.class);
        Instant now = Instant.now();
        long past = visitAt(userId, site, now.minus(7, ChronoUnit.DAYS));
        long upcoming = visitAt(userId, site, now.plus(7, ChronoUnit.DAYS));
        long undecided = visitAt(userId, site, null);
        long atOtherSite = visitAt(userId, otherSite, now.plus(7, ChronoUnit.DAYS));
        jdbc.update("INSERT INTO visit_questions (visit_id, content, source) VALUES (?, '약 바꿔도 되나요', 'USER')", upcoming);
        jdbc.update("INSERT INTO visit_notes (visit_id, content) VALUES (?, '다음엔 공복 기록 가져오기')", upcoming);
        jdbc.update("INSERT INTO visit_notes (visit_id, content) VALUES (?, '인슐린 시작')", past);

        mvc.perform(delete("/api/care-sites/" + site).cookie(access)).andExpect(status().isOk());

        assertThat(deleted("visits", past)).isFalse();          // 지난 일정은 메모·리포트 때문에 남김
        assertThat(deleted("visits", upcoming)).isTrue();
        assertThat(deleted("visits", undecided)).isTrue();
        assertThat(deleted("visits", atOtherSite)).isFalse();   // 다른 병원 일정은 그대로
        assertThat(aliveCount("visit_questions", upcoming)).isZero();   // 지운 일정의 질문·메모도 같이
        assertThat(aliveCount("visit_notes", upcoming)).isZero();
        assertThat(aliveCount("visit_notes", past)).isEqualTo(1);

        mvc.perform(get("/api/visits").cookie(access))
                .andExpect(jsonPath("$.data.items[*].visitId").value(containsInAnyOrder((int) past, (int) atOtherSite)));
    }

    // 테스트 데이터 넣기 (진짜 시계를 쓰는 테스트라 지금 ± 7일로 넉넉하게)
    private long visitAt(Long userId, long careSiteId, Instant at) {
        return jdbc.queryForObject("INSERT INTO visits (user_id, care_site_id, visit_at) VALUES (?, ?, ?) RETURNING id",
                Long.class, userId, careSiteId, at == null ? null : Timestamp.from(at));
    }

    private boolean deleted(String table, long id) {
        return jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM " + table + " WHERE id = ?", Boolean.class, id);
    }

    private int aliveCount(String table, long visitId) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE visit_id = ? AND deleted_at IS NULL",
                Integer.class, visitId);
    }

    @Test
    void 병원을_지우는_중에_그_병원으로_일정을_만들면_지우기가_끝난_뒤_404() throws Exception {
        long site = create(access, site("○○대학교병원", "ENDO"));
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE email = 'jisu@x.com'", Long.class);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection deleting = jdbc.getDataSource().getConnection()) {
            // 병원 지우기가 하는 것처럼 병원 줄을 FOR UPDATE로 잡고 지움 표시까지 한 채로 멈춰 둔다
            deleting.setAutoCommit(false);
            try (PreparedStatement lock = deleting.prepareStatement("SELECT id FROM care_sites WHERE id = ? FOR UPDATE");
                 PreparedStatement mark = deleting.prepareStatement("UPDATE care_sites SET deleted_at = now() WHERE id = ?")) {
                lock.setLong(1, site);
                lock.executeQuery();
                mark.setLong(1, site);
                mark.executeUpdate();
            }

            Future<Integer> creating = pool.submit(() -> mvc.perform(post("/api/visits").cookie(access)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"careSiteId\":" + site + ",\"visitAt\":\"2099-01-01T10:00:00+09:00\"}"))
                    .andReturn().getResponse().getStatus());
            waitUntilSomeoneWaitsForLock();   // 일정 만들기가 병원 줄(FOR SHARE)에서 기다리는 중
            deleting.commit();

            assertThat(creating.get(10, TimeUnit.SECONDS)).isEqualTo(404);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM visits WHERE user_id = ?", Integer.class, userId)).isZero();
    }

    // 다른 연결이 잠금을 기다리기 시작할 때까지 (시간으로 재지 않고 DB 상태를 본다)
    private void waitUntilSomeoneWaitsForLock() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity"
                    + " WHERE datname = current_database() AND wait_event_type = 'Lock'", Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("일정 만들기가 병원 줄 잠금을 기다리지 않았어요");
    }
}
