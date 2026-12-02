package com.dangdang.domain.post;

import com.dangdang.domain.post.infra.PostCheckClient;
import com.dangdang.domain.user.entity.User;
import com.dangdang.domain.user.repository.UserRepository;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.ResourceAccessException;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class PostPrecheckFlowTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean PostCheckClient postCheckClient;   // 진짜 AI 서버 대신

    Cookie jisu;

    @BeforeEach
    void setUp() throws Exception {
        userRepository.save(User.ofEmail("jisu@x.com", "지수", passwordEncoder.encode("abcd1234"), Instant.now()));
        jisu = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"jisu@x.com\",\"password\":\"abcd1234\"}"))
                .andReturn().getResponse().getCookie("ACCESS_TOKEN");
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM users");
        redis.getConnectionFactory().getConnection().serverCommands().flushDb();
    }

    private String body(String title, String content) {
        return "{\"title\":\"" + title + "\",\"content\":\"" + content + "\"}";
    }

    @Test
    void AI가_찾은_문장을_그대로_돌려준다() throws Exception {
        given(postCheckClient.check(any(), any(), anyBoolean())).willReturn(new PostCheckClient.Result(List.of(
                new PostCheckClient.Issue("DOSE", "지난주부터 인슐린 8단위로 늘렸는데 다들 몇 단위 맞으세요?")), true));

        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                        .content(body("식후 1시간 알림", "지난주부터 인슐린 8단위로 늘렸는데 다들 몇 단위 맞으세요?")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.checked").value(true))
                .andExpect(jsonPath("$.data.issues[0].kind").value("DOSE"))
                .andExpect(jsonPath("$.data.issues[0].quote").value("지난주부터 인슐린 8단위로 늘렸는데 다들 몇 단위 맞으세요?"));
    }

    @Test
    void 걸린_종류는_본문_해시로_30분_기억하고_다시_확인해_걸린_게_없으면_지운다() throws Exception {
        given(postCheckClient.check(any(), any(), anyBoolean())).willReturn(new PostCheckClient.Result(List.of(
                new PostCheckClient.Issue("DOSE", "인슐린 8단위"), new PostCheckClient.Issue("MIND", "힘들어요"),
                new PostCheckClient.Issue("DOSE", "두 알")), false));
        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                .content(body("제목", "인슐린 8단위 힘들어요 두 알"))).andExpect(status().isOk());

        Set<String> keys = redis.keys("post:precheck:*");
        assertThat(keys).hasSize(1);
        String key = keys.iterator().next();
        assertThat(key).doesNotContain("인슐린");                                  // 내용은 해시로만
        assertThat(redis.opsForValue().get(key)).isEqualTo("DOSE,MIND");
        assertThat(redis.getExpire(key)).isBetween(1L, 1800L);

        given(postCheckClient.check(any(), any(), anyBoolean())).willReturn(new PostCheckClient.Result(List.of(), false));
        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                .content(body("제목 바꿈", "인슐린 8단위 힘들어요 두 알"))).andExpect(status().isOk());   // 제목은 키에 없다
        assertThat(redis.keys("post:precheck:*")).isEmpty();                       // 마지막 확인 결과만 남긴다
    }

    @Test
    void 전화번호가_있으면_PHONE_이슈로_경고한다() throws Exception {
        given(postCheckClient.check(any(), any(), anyBoolean())).willReturn(new PostCheckClient.Result(List.of(), false));

        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                        .content(body("제목", "궁금하면 010-1234-5678로 연락 주세요")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.checked").value(true))
                .andExpect(jsonPath("$.data.issues[0].kind").value("PHONE"))
                .andExpect(jsonPath("$.data.issues[0].quote").value("010-1234-5678"));
        // 같은 본문으로 올리면 운영자 검토함에 들어가도록 PHONE을 기억한다 (약·용량과 똑같이)
        String key = redis.keys("post:precheck:*").iterator().next();
        assertThat(redis.opsForValue().get(key)).isEqualTo("PHONE");
    }

    @Test
    void AI가_찾은_것과_전화번호를_같이_돌려준다() throws Exception {
        given(postCheckClient.check(any(), any(), anyBoolean())).willReturn(new PostCheckClient.Result(List.of(
                new PostCheckClient.Issue("DOSE", "인슐린 8단위")), true));

        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                        .content(body("제목", "인슐린 8단위. 010 9876 5432 로 연락")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.issues.length()").value(2))
                .andExpect(jsonPath("$.data.issues[0].kind").value("DOSE"))      // AI 이슈 먼저
                .andExpect(jsonPath("$.data.issues[1].kind").value("PHONE"))     // 전화번호 뒤에
                .andExpect(jsonPath("$.data.issues[1].quote").value("010 9876 5432"));
        String key = redis.keys("post:precheck:*").iterator().next();
        assertThat(redis.opsForValue().get(key)).contains("DOSE").contains("PHONE");
    }

    @Test
    void 혈당_숫자나_날짜는_전화번호로_오탐하지_않는다() throws Exception {
        given(postCheckClient.check(any(), any(), anyBoolean())).willReturn(new PostCheckClient.Result(List.of(), false));

        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                        .content(body("기록", "공복 95 식후 140 이고 2026-11-30에 쟀어요")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.issues").isEmpty());
    }

    @Test
    void 걸린_게_없으면_빈_목록() throws Exception {
        given(postCheckClient.check(any(), any(), anyBoolean())).willReturn(new PostCheckClient.Result(List.of(), false));

        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                        .content(body("아침 뭐 드세요?", "공복 혈당 때문에 고민이에요.")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.checked").value(true))
                .andExpect(jsonPath("$.data.issues").isEmpty());
    }

    @Test
    void AI_서버가_죽어도_200이고_글쓰기를_막지_않는다() throws Exception {
        given(postCheckClient.check(any(), any(), anyBoolean())).willThrow(new ResourceAccessException("연결 거부"));

        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                        .content(body("제목", "인슐린 8단위")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.checked").value(false))
                .andExpect(jsonPath("$.data.issues").isEmpty());
    }

    @Test
    void 제목은_비워도_된다() throws Exception {
        given(postCheckClient.check(any(), any(), anyBoolean())).willReturn(new PostCheckClient.Result(List.of(), false));

        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"본문만 있어요\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void 본문이_비면_400이고_AI를_부르지_않는다() throws Exception {
        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                        .content(body("제목", " ")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        verify(postCheckClient, never()).check(any(), any(), anyBoolean());
    }

    @Test
    void 커뮤니티_AI_확인에_동의해야_GPT까지_본다() throws Exception {
        given(postCheckClient.check(any(), any(), anyBoolean())).willReturn(new PostCheckClient.Result(List.of(), false));
        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                .content(body("제목", "인슐린 4단위"))).andExpect(status().isOk());
        verify(postCheckClient).check(any(), any(), eq(false));

        mvc.perform(post("/api/me/consents").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[{\"type\":\"COMMUNITY_AI_CHECK\",\"granted\":true}]}")).andExpect(status().isOk());
        mvc.perform(post("/api/posts/precheck").cookie(jisu).contentType(MediaType.APPLICATION_JSON)
                .content(body("제목", "인슐린 4단위"))).andExpect(status().isOk());
        verify(postCheckClient).check(any(), any(), eq(true));
    }

    @Test
    void 로그인_안_하면_401() throws Exception {
        mvc.perform(post("/api/posts/precheck").contentType(MediaType.APPLICATION_JSON)
                        .content(body("제목", "본문")))
                .andExpect(status().isUnauthorized());
    }
}
