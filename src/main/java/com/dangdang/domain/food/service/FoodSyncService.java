package com.dangdang.domain.food.service;

import com.dangdang.domain.food.infra.FoodListClient;
import com.dangdang.domain.food.repository.FoodSyncRepository;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.ClockProvider;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

// 식약처 식품영양성분DB 전체 목록 -> foods (있으면 고치고 없으면 넣음, 지우지 않음)
// - 500줄씩 받아서 쪽마다 바로 저장. 한 쪽이 실패하면 3번까지 다시
// - 음식·가공식품·원재료가 섞인 34만 줄을 다 훑는다 (음식이 앞쪽 2만 줄에 몰려 있지만, 새 음식이 뒤에 붙을 수 있어서)
//   695쪽, 한 쪽 3초쯤 → 한 바퀴 35분 남짓. 하루 호출 한도(개발 계정 10,000) 안
// - 서버가 여러 대여도 한 번에 한 대만 (shedlock 표, 이름 foodSync)
// - 끝나면 이름이 바뀌거나 새로 들어온 음식의 이름 벡터를 채운다 (채우기가 켜진 서버만)
@Slf4j
@Service
public class FoodSyncService {

    static final int PAGE_SIZE = 500;                  // 식약처 최대 (넘으면 resultCode 11)
    private static final int MAX_PAGES = 2_000;        // 100만 줄. 혹시 끝이 안 나도 여기서 멈춤
    private static final int TRIES = 3;
    private static final String LOCK_NAME = "foodSync";
    private static final Duration LOCK_AT_MOST = Duration.ofHours(3);

    private final FoodListClient client;
    private final FoodSyncRepository repository;
    private final Clock clock;
    private final ObjectProvider<FoodEmbeddingFiller> embeddingFiller;
    // 병원 동기화와 같은 shedlock 표를 쓰는 잠금 (알림 스케줄러용 LockProvider 빈은 테스트에서 꺼져 있음)
    private final LockProvider lockProvider;

    private final AtomicBoolean running = new AtomicBoolean(false);

    public FoodSyncService(FoodListClient client, FoodSyncRepository repository, Clock clock,
                           ObjectProvider<FoodEmbeddingFiller> embeddingFiller, JdbcTemplate jdbcTemplate) {
        this.client = client;
        this.repository = repository;
        this.clock = clock;
        this.embeddingFiller = embeddingFiller;
        this.lockProvider = new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(jdbcTemplate)
                .usingDbTime()
                .build());
    }

    // total = 식약처 전체 줄 수(음식 아닌 것 포함), received = 받은 줄, foods = 그중 음식,
    // changed = 새로 넣었거나 값이 바뀐 음식, completed = 끝까지 받았는지
    public record Result(int total, int received, int foods, int changed, boolean completed) {

        static Result skipped() {
            return new Result(-1, 0, 0, 0, false);
        }
    }

    // 다른 스레드에서 시작하고 바로 돌아옴 (매주 일정). 이 서버에서 이미 도는 중이면 false
    public boolean startInBackground() {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        Thread.ofVirtual().name("food-sync").start(() -> {
            try {
                runLocked();
            } catch (RuntimeException e) {
                log.error("[FoodSync] 예상 못 한 오류로 멈춤", e);
            } finally {
                running.set(false);
            }
        });
        return true;
    }

    // 지금 스레드에서 끝까지 (테스트). 이미 도는 중이면 건너뜀
    public Result syncAll() {
        if (!running.compareAndSet(false, true)) {
            log.warn("[FoodSync] 이 서버에서 이미 도는 중이라 건너뜀");
            return Result.skipped();
        }
        try {
            return runLocked();
        } finally {
            running.set(false);
        }
    }

    private Result runLocked() {
        // 잠금 시각은 앱 Clock이 아니라 ShedLock 시계로 (HospitalSyncService와 같은 이유)
        Optional<SimpleLock> lock = lockProvider.lock(
                new LockConfiguration(ClockProvider.now(), LOCK_NAME, LOCK_AT_MOST, Duration.ZERO));
        if (lock.isEmpty()) {
            log.warn("[FoodSync] 다른 서버에서 도는 중이라 건너뜀");
            return Result.skipped();
        }
        try {
            Result result = runOnce();
            if (result.changed() > 0) {
                embeddingFiller.ifAvailable(FoodEmbeddingFiller::fill);
            }
            return result;
        } finally {
            lock.get().unlock();
        }
    }

    private Result runOnce() {
        LocalDate today = LocalDate.now(clock);
        log.info("[FoodSync] 시작");
        int total = -1;
        int received = 0;
        int foods = 0;
        int changed = 0;
        for (int page = 1; page <= MAX_PAGES; page++) {
            FoodListClient.Page result = fetchWithRetry(page);
            if (result == null) {
                log.error("[FoodSync] {}쪽에서 멈춤. 그 전까지 고친 {}줄은 저장됨", page, changed);
                return new Result(total, received, foods, changed, false);
            }
            if (total < 0) {
                total = result.totalCount();
            }
            if (result.received() == 0) {
                break;   // 전체 수보다 일찍 빈 쪽이 오면 아래에서 「끝까지 못 받음」
            }
            received += result.received();
            foods += result.rows().size();
            changed += repository.upsert(result.rows(), today);
            if (page % 100 == 0) {
                log.info("[FoodSync] {}쪽까지 {}/{}줄, 음식 {}줄", page, received, total, foods);
            }
            if (received >= total) {
                break;
            }
        }
        boolean completed = total > 0 && received >= total;
        log.info("[FoodSync] {} 전체={} 받음={} 음식={} 고침={}", completed ? "끝" : "끝까지 못 받음",
                total, received, foods, changed);
        return new Result(total, received, foods, changed, completed);
    }

    // 실패하면 1초, 2초 쉬고 다시. 3번 다 실패하면 null
    private FoodListClient.Page fetchWithRetry(int page) {
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            try {
                return client.fetchPage(page, PAGE_SIZE);
            } catch (RuntimeException e) {
                log.warn("[FoodSync] {}쪽 {}번째 실패 - {}", page, attempt, reason(e));
                if (attempt < TRIES) {
                    sleep(attempt * 1_000L);
                }
            }
        }
        return null;
    }

    // 연결 실패나 4xx/5xx 예외 메시지에는 serviceKey가 든 요청 주소가 통째로 들어가서 종류만 남긴다
    // 식약처가 200으로 준 오류(parse의 IllegalStateException)는 응답 메시지라 키가 없어서 그대로 남긴다
    public static String reason(RuntimeException e) {
        return e instanceof IllegalStateException ? e.getMessage() : e.getClass().getSimpleName();
    }

        private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
