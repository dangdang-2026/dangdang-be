package com.dangdang.domain.food;

import com.dangdang.domain.food.infra.FoodEmbeddingClient;
import com.dangdang.domain.food.repository.FoodEmbeddingRepository;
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
import org.springframework.web.client.ResourceAccessException;

import java.time.Instant;
import java.util.List;

import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 비슷한 음식 검색(GET /api/foods/similar) 흐름 테스트 — 글자 검색 0건일 때 쓰는 보조 검색: 오타(#263) → 벡터(#241)
// AI 임베딩 서버는 가짜로 두고, 음식 벡터(name_embedding)만 직접 넣어 거리로 걸러지는지 본다
@SpringBootTest
@AutoConfigureMockMvc
class FoodSimilarFlowTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository userRepository;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired JdbcTemplate jdbc;
    @Autowired FoodEmbeddingRepository foodEmbeddingRepository;

    @MockitoBean FoodEmbeddingClient foodEmbeddingClient;   // 진짜 AI 서버 대신 (안 정하면 빈 목록)

    Cookie access;

    @BeforeEach
    void loginFirst() throws Exception {
        userRepository.save(User.ofEmail("jisu@x.com", "테스트", passwordEncoder.encode("abcd1234"), Instant.now()));
        access = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"jisu@x.com\",\"password\":\"abcd1234\"}"))
                .andReturn().getResponse().getCookie("ACCESS_TOKEN");
        // 다른 음식에 남아 있는 벡터를 비워 이 테스트가 넣은 것만 걸리게
        jdbc.update("UPDATE foods SET name_embedding = NULL WHERE name_embedding IS NOT NULL");
    }

    @AfterEach
    void clean() {
        jdbc.update("UPDATE foods SET name_embedding = NULL WHERE name_embedding IS NOT NULL");
        jdbc.update("DELETE FROM users");
    }

    @Test
    void 뜻이_가까운_음식만_붙고_먼_음식은_빠진다() throws Exception {
        // 쫄면에만 같은 벡터(거리 0), 김밥은 먼 벡터(거리 1). AI가 찾는 이름을 쫄면과 같은 벡터로 바꿔 준다
        foodEmbeddingRepository.save("쫄면", unit(0));
        foodEmbeddingRepository.save("김밥", unit(1));
        given(foodEmbeddingClient.embed(List.of("없는음식이름쀍"))).willReturn(List.of(unit(0)));

        mvc.perform(get("/api/foods/similar").cookie(access).param("q", "없는음식이름쀍"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].foodCode").value("D103-173000000-0001"))   // 쫄면
                .andExpect(jsonPath("$.data[*].name", everyItem(not("김밥"))));            // 먼 음식은 안 붙음
    }

    @Test
    void 오타는_글자가_비슷한_음식으로_찾고_AI는_안_부른다() throws Exception {
        // 오타 단계 (#263, 자모 유사도 0.6). 글자 검색으로는 0건인 오타들
        String[][] cases = {
                {"떡볶기", "떡볶이"},
                {"김치찌계", "김치찌개"},
                {"탕수유", "탕수육"},
                {"순댓국", "순대국"},   // 동의어 사전에서 뺀 표기 → 이제 오타 단계가 찾음
                {"육계장", "육개장"},
        };
        for (String[] c : cases) {
            mvc.perform(get("/api/foods").cookie(access).param("q", c[0]))
                    .andExpect(jsonPath("$.data.totalElements").value(0));            // 글자 검색은 0건
            mvc.perform(get("/api/foods/similar").cookie(access).param("q", c[0]))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].name", startsWith(c[1])));
        }
        then(foodEmbeddingClient).should(never()).embed(any());                         // 오타로 찾으면 벡터까지 안 감
    }

    @Test
    void 오타로_못_찾으면_벡터로_넘어간다() throws Exception {
        // "없는음식이름쀍"은 어떤 음식과도 자모 유사도 0.6 미만 → 벡터 단계
        foodEmbeddingRepository.save("쫄면", unit(0));
        given(foodEmbeddingClient.embed(List.of("없는음식이름쀍"))).willReturn(List.of(unit(0)));

        mvc.perform(get("/api/foods/similar").cookie(access).param("q", "없는음식이름쀍"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].foodCode").value("D103-173000000-0001"));
        then(foodEmbeddingClient).should().embed(List.of("없는음식이름쀍"));
    }

    @Test
    void 가까운_게_없으면_빈_목록() throws Exception {
        foodEmbeddingRepository.save("김밥", unit(1));   // 거리 1 (임계값 0.20 밖)
        given(foodEmbeddingClient.embed(List.of("없는음식이름쀍"))).willReturn(List.of(unit(0)));

        mvc.perform(get("/api/foods/similar").cookie(access).param("q", "없는음식이름쀍"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void AI_서버가_실패해도_200에_빈_목록() throws Exception {
        given(foodEmbeddingClient.embed(any())).willThrow(new ResourceAccessException("timeout"));

        mvc.perform(get("/api/foods/similar").cookie(access).param("q", "아무거나"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void 잘못된_값이면_400() throws Exception {
        mvc.perform(get("/api/foods/similar").cookie(access).param("q", "   "))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        mvc.perform(get("/api/foods/similar").cookie(access).param("q", "가".repeat(101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        mvc.perform(get("/api/foods/similar").cookie(access))   // q 없음
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        for (String size : List.of("0", "21")) {
            mvc.perform(get("/api/foods/similar").cookie(access).param("q", "쫄면").param("size", size))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode").value("GLOBAL_40001"));
        }
    }

    @Test
    void 로그인_안_하면_401() throws Exception {
        mvc.perform(get("/api/foods/similar").param("q", "쫄면"))
                .andExpect(status().isUnauthorized());
    }

    // i번째 칸만 1인 1536차원 벡터 (서로 다른 i끼리는 코사인 거리 1)
    private static float[] unit(int i) {
        float[] v = new float[1536];
        v[i] = 1f;
        return v;
    }
}
