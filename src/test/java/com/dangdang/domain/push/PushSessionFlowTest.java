package com.dangdang.domain.push;

import com.dangdang.domain.push.entity.PushSubscription;
import com.dangdang.domain.push.enums.PushSendResult;
import com.dangdang.domain.push.infra.PushMessage;
import com.dangdang.domain.push.infra.WebPushSender;
import com.dangdang.domain.user.entity.User;
import com.dangdang.domain.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 푸시 구독을 로그인 세션(refresh 토큰 jti)에 묶기 (#173)
// 로그아웃한 기기·로그인이 만료된 기기에는 그 계정 알림이 가지 않게
@SpringBootTest
@AutoConfigureMockMvc
class PushSessionFlowTest {

    static final String PHONE = "https://web.push.apple.com/phone";
    static final String LAPTOP = "https://fcm.googleapis.com/fcm/send/laptop";

    // 진짜 푸시 서버 대신: 어느 기기로 보냈는지 적어 둔다
    static class FakeSender implements WebPushSender {
        final List<String> sentTo = new ArrayList<>();

        @Override
        public PushSendResult send(PushSubscription subscription, PushMessage message) {
            sentTo.add(subscription.getEndpoint());
            return PushSendResult.SENT;
        }
    }

    @TestConfiguration
    static class FakePush {
        @Bean
        @Primary
        FakeSender sessionFakeSender() {
            return new FakeSender();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;
    @Autowired FakeSender fakeSender;

    // 로그인 한 번 = 세션 하나 (쿠키 두 개)
    record Session(Cookie access, Cookie refresh) {
        Cookie[] both() {
            return new Cookie[]{access, refresh};
        }
    }

    @BeforeEach
    void setUp() {
        userRepository.save(User.ofEmail("jisu@x.com", "지수", passwordEncoder.encode("abcd1234"), Instant.now()));
    }

    @AfterEach
    void clean() { // users를 지우면 push_subscriptions도 같이 지워진다 (ON DELETE CASCADE)
        jdbc.update("DELETE FROM users");
        redis.getConnectionFactory().getConnection().serverCommands().flushDb();
        fakeSender.sentTo.clear();
    }

    private Session login() throws Exception {
        MockHttpServletResponse res = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"jisu@x.com\",\"password\":\"abcd1234\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse();
        return new Session(res.getCookie("ACCESS_TOKEN"), res.getCookie("REFRESH_TOKEN"));
    }

    private ResultActions subscribe(Cookie[] cookies, String endpoint) throws Exception {
        return mvc.perform(post("/api/push-subscriptions").cookie(cookies).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endpoint\":\"" + endpoint + "\",\"keys\":{\"p256dh\":\"key\",\"auth\":\"secret\"}}"));
    }

    private String jtiOf(String endpoint) {
        return jdbc.queryForObject("SELECT refresh_jti FROM push_subscriptions WHERE endpoint = ?", String.class, endpoint);
    }

    private ResultActions sendTest(Session s) throws Exception {
        return mvc.perform(post("/api/push-subscriptions/test").cookie(s.access()));
    }

    @Test
    void 구독은_지금_로그인_세션에_묶이고_refresh_쿠키가_없으면_예전처럼_비어_있다() throws Exception {
        Session phone = login();
        subscribe(phone.both(), PHONE).andExpect(status().isCreated());
        assertThat(jtiOf(PHONE)).isNotNull();
        assertThat(redis.hasKey("refresh:" + jtiOf(PHONE))).isTrue();   // 그 세션의 refresh 토큰 번호

        subscribe(new Cookie[]{phone.access()}, LAPTOP).andExpect(status().isCreated());   // refresh 쿠키 없이
        assertThat(jtiOf(LAPTOP)).isNull();
    }

    @Test
    void 로그아웃하면_그_기기_구독만_끊기고_다른_기기에는_계속_간다() throws Exception {
        Session phone = login();
        Session laptop = login();
        subscribe(phone.both(), PHONE).andExpect(status().isCreated());
        subscribe(laptop.both(), LAPTOP).andExpect(status().isCreated());

        mvc.perform(post("/api/auth/logout").cookie(phone.both())).andExpect(status().isOk());

        assertThat(jdbc.queryForObject("SELECT revoked_at FROM push_subscriptions WHERE endpoint = ?",
                Instant.class, PHONE)).isNotNull();
        assertThat(jtiOf(PHONE)).isNull();
        sendTest(laptop).andExpect(status().isOk()).andExpect(jsonPath("$.data.sentCount").value(1));
        assertThat(fakeSender.sentTo).containsExactly(LAPTOP);
    }

    @Test
    void 토큰을_재발급하면_구독이_새_세션으로_옮겨_가서_계속_간다() throws Exception {
        Session phone = login();
        subscribe(phone.both(), PHONE).andExpect(status().isCreated());
        String before = jtiOf(PHONE);

        MockHttpServletResponse res = mvc.perform(post("/api/auth/refresh").cookie(phone.refresh()))
                .andExpect(status().isOk()).andReturn().getResponse();
        Session renewed = new Session(res.getCookie("ACCESS_TOKEN"), res.getCookie("REFRESH_TOKEN"));

        assertThat(jtiOf(PHONE)).isNotEqualTo(before);
        assertThat(redis.hasKey("refresh:" + jtiOf(PHONE))).isTrue();
        sendTest(renewed).andExpect(status().isOk());
        assertThat(fakeSender.sentTo).containsExactly(PHONE);

        // 새 세션으로 로그아웃해도 끊긴다
        mvc.perform(post("/api/auth/logout").cookie(renewed.both())).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT revoked_at FROM push_subscriptions WHERE endpoint = ?",
                Instant.class, PHONE)).isNotNull();
    }

    @Test
    void 로그인이_만료된_기기에는_안_보내고_세션_없는_예전_구독에는_보낸다() throws Exception {
        Session phone = login();
        Session laptop = login();
        subscribe(phone.both(), PHONE).andExpect(status().isCreated());
        subscribe(laptop.both(), LAPTOP).andExpect(status().isCreated());
        jdbc.update("UPDATE push_subscriptions SET refresh_jti = NULL WHERE endpoint = ?", LAPTOP);   // 칸이 생기기 전 구독
        redis.delete("refresh:" + jtiOf(PHONE));   // 휴대폰 로그인이 만료됨 (14일)

        sendTest(laptop).andExpect(status().isOk()).andExpect(jsonPath("$.data.sentCount").value(1));
        assertThat(fakeSender.sentTo).containsExactly(LAPTOP);
    }

    @Test
    void 살아_있는_기기가_하나도_없으면_테스트_알림은_보낼_곳이_없다() throws Exception {
        Session phone = login();
        subscribe(phone.both(), PHONE).andExpect(status().isCreated());
        redis.delete("refresh:" + jtiOf(PHONE));

        sendTest(phone).andExpect(status().isNotFound()).andExpect(jsonPath("$.errorCode").value("PUSH_40402"));
        assertThat(fakeSender.sentTo).isEmpty();
    }

    @Test
    void 오늘_화면_pushReady도_보낼_때와_같은_기준() throws Exception {
        Session phone = login();
        subscribe(phone.both(), PHONE).andExpect(status().isCreated());
        mvc.perform(get("/api/today").cookie(phone.access())).andExpect(jsonPath("$.data.pushReady").value(true));

        redis.delete("refresh:" + jtiOf(PHONE));   // 로그인 만료 → 받을 기기가 없음
        Session again = login();
        mvc.perform(get("/api/today").cookie(again.access())).andExpect(jsonPath("$.data.pushReady").value(false));
    }

    @Test
    void 같은_기기에서_다시_로그인해_구독하면_새_세션으로_다시_살아난다() throws Exception {
        Session first = login();
        subscribe(first.both(), PHONE).andExpect(status().isCreated());
        mvc.perform(post("/api/auth/logout").cookie(first.both())).andExpect(status().isOk());

        Session second = login();
        subscribe(second.both(), PHONE).andExpect(status().isCreated());
        assertThat(jdbc.queryForObject("SELECT revoked_at FROM push_subscriptions WHERE endpoint = ?",
                Instant.class, PHONE)).isNull();
        sendTest(second).andExpect(status().isOk());
        assertThat(fakeSender.sentTo).containsExactly(PHONE);
    }
}
