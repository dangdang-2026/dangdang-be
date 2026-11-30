package com.dangdang.domain.food.scheduler;

import com.dangdang.domain.food.service.FoodSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// 매주 월 04:00 식약처 음식 데이터 다시 받기 (03:30 DB 백업, 일 04:30 병원 동기화와 안 겹치게)
// 처음 적재는 마이그레이션(V20261118_2)이 했으니 앱이 뜰 때는 안 돈다
// 가상 스레드로 넘기고 바로 돌아온다 (스케줄러 스레드를 35분씩 잡지 않게)
// food-sync.enabled=true 인 서버에서만 생김 (로컬·테스트는 안 생김)
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "food-sync.enabled", havingValue = "true")
public class FoodSyncScheduler {

    private final FoodSyncService foodSyncService;

    @Scheduled(cron = "0 0 4 * * MON", zone = "Asia/Seoul")
    public void weekly() {
        foodSyncService.startInBackground();
    }
}
