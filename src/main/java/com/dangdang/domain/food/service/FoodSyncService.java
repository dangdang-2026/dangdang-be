package com.dangdang.domain.food.service;

import com.dangdang.domain.food.infra.FoodListClient;
import com.dangdang.domain.food.repository.FoodSyncRepository;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.core.ClockProvider;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.support.KeepAliveLockProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

// 식약처 식품영양성분DB 전체 목록 -> foods (있으면 고치고 없으면 넣음, 지우지 않음)
// - 500줄씩 받아서 쪽마다 바로 저장. 한 쪽이 실패하면 30초·1분·2분 쉬며 4번까지 (#266)
//   그래도 실패한 쪽은 건너뛰고 끝까지 받은 뒤, 그 쪽만 마지막에 한 번 더 받음
//   원재료(R)는 맨 뒤쪽(314쪽~)에 있어서 앞에서 멈추면 하나도 안 들어옴 (12-07 운영: 식약처가 1~2분 끊겨 멈춤)
//   연속 5쪽이 실패하면 식약처가 죽은 걸로 보고 멈춤 (695쪽을 쪽마다 3분 반씩 기다리지 않게)
// - 음식·가공식품·원재료가 섞인 34만 줄을 다 훑는다 (음식이 앞쪽 2만 줄에 몰려 있지만, 새 음식이 뒤에 붙을 수 있어서)
//   695쪽, 한 쪽 3초쯤 → 한 바퀴 35분 남짓. 하루 호출 한도(개발 계정 10,000) 안
// - 서버가 여러 대여도 한 번에 한 대만 (shedlock 표, 이름 foodSync)
// - 끝나면 이름이 바뀌거나 새로 들어온 음식의 이름 벡터를 채운다 (채우기가 켜진 서버만)
@Slf4j
@Service
public class FoodSyncService {

    static final int PAGE_SIZE = 500;                  // 식약처 최대 (넘으면 resultCode 11)
    private static final int MAX_PAGES = 2_000;        // 100만 줄. 혹시 끝이 안 나도 여기서 멈춤
    private static final int TRIES = 4;                // 사이에 retryWait × 1, 2, 4 (기본 30초 → 30초·1분·2분, 3분 반까지 버팀)
    private static final int MAX_FAILED_IN_ROW = 5;    // 연속 이만큼 쪽이 실패하면 멈춤
    private static final String LOCK_NAME = "foodSync";
    // 잠금은 10분씩 잡고, 도는 동안 KeepAliveLockProvider가 5분마다 늘림 (#266 코드래빗 리뷰)
    //   재시도가 길어져 몇 시간이 걸려도 끝날 때까지 잠금이 안 풀려 다른 서버와 안 겹침
    //   서버가 죽으면(배포로 옛 서버가 내려가는 등) 늘리기도 멈춰서 10분 안에 풀림 (전엔 3시간 고정이라 그동안 다시 못 받음)
    private static final Duration LOCK_AT_MOST = Duration.ofMinutes(10);

    private final FoodListClient client;
    private final FoodSyncRepository repository;
    private final Clock clock;
    private final ObjectProvider<FoodEmbeddingFiller> embeddingFiller;
    // 병원 동기화와 같은 shedlock 표를 쓰는 잠금 (알림 스케줄러용 LockProvider 빈은 테스트에서 꺼져 있음)
    private final LockProvider lockProvider;
    private final ScheduledExecutorService lockKeeper;   // 잠금 늘리기용 스레드 하나
    private final Duration retryWait;          // 테스트는 0초 (src/test/resources/application.properties)

    private final AtomicBoolean running = new AtomicBoolean(false);

    public FoodSyncService(FoodListClient client, FoodSyncRepository repository, Clock clock,
                           ObjectProvider<FoodEmbeddingFiller> embeddingFiller, JdbcTemplate jdbcTemplate,
                           @Value("${food-sync.retry-wait:30s}") Duration retryWait) {
        this.client = client;
        this.retryWait = retryWait;
        this.repository = repository;
        this.clock = clock;
        this.embeddingFiller = embeddingFiller;
        this.lockKeeper = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().name("food-sync-lock").daemon().factory());
        this.lockProvider = new KeepAliveLockProvider(
                new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                        .withJdbcTemplate(jdbcTemplate)
                        .usingDbTime()
                        .build()),
                lockKeeper);
    }

    @PreDestroy
    void stopLockKeeper() {
        lockKeeper.shutdownNow();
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

    // 이 서버에서 받는 중인지 (운영자 상태)
    public boolean isRunning() {
        return running.get();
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
        Tally tally = new Tally();
        List<Integer> failed = new ArrayList<>();
        int failedInRow = 0;
        for (int page = 1; page <= MAX_PAGES; page++) {
            // 건너뛴 쪽은 다 찬 쪽(500줄)으로 쳐서 끝을 정함. 실패한 쪽 뒤에도 따짐 (마지막 쪽이 실패해도 없는 쪽을 안 부르게)
            if (tally.total >= 0 && tally.received + (long) failed.size() * PAGE_SIZE >= tally.total) {
                break;
            }
            FoodListClient.Page result = fetchWithRetry(page);
            if (result == null) {
                failed.add(page);
                if (++failedInRow >= MAX_FAILED_IN_ROW) {
                    log.error("[FoodSync] {}쪽까지 연속 {}쪽 실패해서 멈춤. 그 전까지 고친 {}줄은 저장됨",
                            page, failedInRow, tally.changed);
                    return tally.result(false);
                }
                continue;   // 건너뛰고 다음 쪽. 끝까지 간 뒤 다시 받음
            }
            failedInRow = 0;
            if (result.received() == 0) {
                tally.add(result, 0);   // 전체 수만 남김
                break;   // 전체 수보다 일찍 빈 쪽이 오면 아래에서 「끝까지 못 받음」
            }
            tally.add(result, repository.upsert(result.rows(), today));
            if (page % 100 == 0) {
                log.info("[FoodSync] {}쪽까지 {}/{}줄, 음식 {}줄", page, tally.received, tally.total, tally.foods);
            }
        }
        List<Integer> stillFailed = new ArrayList<>();
        for (int page : failed) {
            FoodListClient.Page result = fetchWithRetry(page);
            if (result == null) {
                stillFailed.add(page);
            } else {
                tally.add(result, repository.upsert(result.rows(), today));
            }
        }
        if (!failed.isEmpty()) {
            log.warn("[FoodSync] 건너뛴 쪽 {} 다시 받음. 그래도 못 받은 쪽 {}", failed, stillFailed);
        }
        boolean completed = tally.total > 0 && tally.received >= tally.total && stillFailed.isEmpty();
        log.info("[FoodSync] {} 전체={} 받음={} 음식={} 고침={}", completed ? "끝" : "끝까지 못 받음",
                tally.total, tally.received, tally.foods, tally.changed);
        return tally.result(completed);
    }

    // 받은 수 세기 (가는 길에 받은 쪽과 마지막에 다시 받은 쪽을 같이 셈). total은 처음 받은 쪽에서 앎
    private static final class Tally {
        int total = -1;
        int received;
        int foods;
        int changed;

        void add(FoodListClient.Page page, int changedRows) {
            if (total < 0) {
                total = page.totalCount();
            }
            received += page.received();
            foods += page.rows().size();
            changed += changedRows;
        }

        Result result(boolean completed) {
            return new Result(total, received, foods, changed, completed);
        }
    }

    // 실패하면 30초, 1분, 2분 쉬고 다시 (retryWait × 1, 2, 4). 4번 다 실패하면 null
    private FoodListClient.Page fetchWithRetry(int page) {
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            try {
                return client.fetchPage(page, PAGE_SIZE);
            } catch (RuntimeException e) {
                log.warn("[FoodSync] {}쪽 {}번째 실패 - {}", page, attempt, reason(e));
                if (attempt < TRIES) {
                    sleep(retryWait.toMillis() << (attempt - 1));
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
