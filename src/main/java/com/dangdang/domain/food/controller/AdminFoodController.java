package com.dangdang.domain.food.controller;

import com.dangdang.domain.food.repository.FoodRepository;
import com.dangdang.domain.food.service.FoodSyncService;
import com.dangdang.global.common.BaseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

// 식약처 음식 목록 지금 다시 받기 (#266). 병원 목록(AdminHospitalController)과 같은 방식
// /api/admin/** 는 SecurityConfig에서 ADMIN만 들어온다
@Tag(name = "Admin · Food", description = "운영자 음식 목록 적재 API")
@RestController
@RequestMapping("/api/admin/foods")
@RequiredArgsConstructor
public class AdminFoodController {

    private final FoodSyncService foodSyncService;
    private final FoodRepository foodRepository;

    // count = 받아 둔 음식 수(원재료 포함), rawCount = 그중 원재료(식품코드 R…), running = 이 서버에서 받는 중인지
    public record SyncStatus(long count, long rawCount, boolean running) {
    }

    @Operation(
            summary = "[ 운영자 | 토큰 O(ADMIN) | 음식 목록 지금 다시 받기 ]",
            description =
                    """
                    **Parameters** 없음
                    **Returns** 202. 뒤에서 식약처 전체 목록(약 35만 줄, 695쪽)을 받기 시작함 (35분 남짓, 식약처가 끊기면 더 걸림). 이미 도는 중이면 시작하지 않고 running=true.
                    매주 월 04:00 정기 동기화와 같은 일. 다른 서버에서 도는 중이면 그 서버가 끝날 때까지 건너뜀
                    진행은 GET /api/admin/foods 의 count·rawCount·running, 서버 로그 [FoodSync]로 확인
                    """)
    @PostMapping("/sync")
    public ResponseEntity<BaseResponse<SyncStatus>> sync() {
        boolean started = foodSyncService.startInBackground();
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(BaseResponse.success(202, started ? "음식 목록 받기를 시작했습니다." : "이미 받는 중입니다.",
                        new SyncStatus(foodRepository.count(), foodRepository.countRawIngredients(), true)));
    }

    @Operation(
            summary = "[ 운영자 | 토큰 O(ADMIN) | 음식 목록 상태 ]",
            description =
                    """
                    **Parameters** 없음
                    **Returns** count(받아 둔 음식 수, 원재료 포함) · rawCount(그중 원재료 수, 다 받으면 약 3,600) · running(이 서버에서 받는 중인지)
                    """)
    @GetMapping
    public ResponseEntity<BaseResponse<SyncStatus>> status() {
        return ResponseEntity.ok(BaseResponse.success(200, "음식 목록 상태 조회에 성공했습니다.",
                new SyncStatus(foodRepository.count(), foodRepository.countRawIngredients(),
                        foodSyncService.isRunning())));
    }
}
