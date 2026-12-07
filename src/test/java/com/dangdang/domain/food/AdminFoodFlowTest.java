package com.dangdang.domain.food;

import com.dangdang.domain.food.service.FoodSyncService;
import com.dangdang.domain.user.entity.User;
import com.dangdang.domain.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 운영자 음식 목록 다시 받기·상태 (#266). 실제 동기화는 FoodSyncFlowTest에서 보고, 여기선 동기화를 가짜로 둠
@SpringBootTest
@AutoConfigureMockMvc
class AdminFoodFlowTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean FoodSyncService foodSyncService;

    Cookie admin;
    Cookie member;

    @BeforeEach
    void setUp() throws Exception {
        userRepository.save(User.ofEmail("admin@x.com", "운영자", passwordEncoder.encode("abcd1234"), Instant.now()));
        userRepository.save(User.ofEmail("jisu@x.com", "테스트", passwordEncoder.encode("abcd1234"), Instant.now()));
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE email = 'admin@x.com'");
        admin = login("admin@x.com");
        member = login("jisu@x.com");
        jdbc.update("""
                INSERT INTO foods (food_code, name, rep_name, category, origin, base_unit, kcal, source_version)
                VALUES ('R999-TEST', '시험바나나_생것', '시험바나나', '과일류', 1, 'g', 90, '2026-12-07')
                """);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM foods WHERE food_code = 'R999-TEST'");
        jdbc.update("DELETE FROM users");
    }

    private Cookie login(String email) throws Exception {
        return mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"abcd1234\"}"))
                .andReturn().getResponse().getCookie("ACCESS_TOKEN");
    }

    private long count(String where) {
        return jdbc.queryForObject("SELECT count(*) FROM foods" + where, Long.class);
    }

    @Test
    void 운영자는_지금_다시_받기를_시작하고_202() throws Exception {
        given(foodSyncService.startInBackground()).willReturn(true);

        mvc.perform(post("/api/admin/foods/sync").cookie(admin))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.message").value("음식 목록 받기를 시작했습니다."))
                .andExpect(jsonPath("$.data.count").value(count("")))
                .andExpect(jsonPath("$.data.rawCount").value(count(" WHERE food_code LIKE 'R%'")))
                .andExpect(jsonPath("$.data.running").value(true));
        then(foodSyncService).should().startInBackground();
    }

    @Test
    void 이미_받는_중이면_새로_시작하지_않는다() throws Exception {
        given(foodSyncService.startInBackground()).willReturn(false);

        mvc.perform(post("/api/admin/foods/sync").cookie(admin))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.message").value("이미 받는 중입니다."))
                .andExpect(jsonPath("$.data.running").value(true));
    }

    @Test
    void 상태는_음식_수_원재료_수_받는_중인지() throws Exception {
        given(foodSyncService.isRunning()).willReturn(false);

        mvc.perform(get("/api/admin/foods").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(count("")))
                .andExpect(jsonPath("$.data.rawCount").value(count(" WHERE food_code LIKE 'R%'")))
                .andExpect(jsonPath("$.data.running").value(false));
    }

    @Test
    void 운영자가_아니면_403_로그인을_안_했으면_401() throws Exception {
        mvc.perform(post("/api/admin/foods/sync").cookie(member))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.errorCode").value("AUTH_40301"));
        mvc.perform(get("/api/admin/foods").cookie(member))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/foods/sync")).andExpect(status().isUnauthorized());
        then(foodSyncService).should(never()).startInBackground();
    }
}
