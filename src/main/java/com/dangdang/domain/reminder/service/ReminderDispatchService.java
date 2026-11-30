package com.dangdang.domain.reminder.service;

import com.dangdang.domain.meal.entity.Meal;
import com.dangdang.domain.meal.repository.MealRepository;
import com.dangdang.domain.pregnancy.service.MeasurementPause;
import com.dangdang.domain.push.dto.response.PushDeliveryResponse;
import com.dangdang.domain.push.service.PushSendService;
import com.dangdang.domain.reminder.entity.Reminder;
import com.dangdang.domain.reminder.enums.ReminderStatus;
import com.dangdang.domain.reminder.repository.ReminderRepository;
import com.dangdang.domain.user.entity.NotificationPreference;
import com.dangdang.domain.user.repository.NotificationPreferenceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

// @Transactional을 일부러 안 붙임 — 푸시 서버를 기다리는 동안 DB 연결을 붙잡지 않게
@Slf4j
@Service
@RequiredArgsConstructor
public class ReminderDispatchService {

    static final Duration RETRY_WINDOW = Duration.ofMinutes(5);   // 푸시 서버가 잠깐 실패하면 5분까지 다시 시도
    static final Duration RENOTIFY_AFTER = Duration.ofMinutes(10);  // 보내고 10분 뒤 한 번 더
    static final Duration RENOTIFY_MAX_AGE = Duration.ofHours(1);   // 1시간 넘게 지난 알림은 다시 울리지 않는다
    private static final Limit BATCH = Limit.of(100);               // 한 번에 100개씩 읽는다
    static final Duration CLAIM_FOR = Duration.ofMinutes(2);        // 한 건 보내는 동안 「보내는 중」으로 잡아 두는 시간 (푸시 대기보다 넉넉히)
    static final Duration ROUND_LIMIT = Duration.ofSeconds(20);     // 한 바퀴는 20초까지 (뒤에 도는 재알림·산후 알림이 너무 밀리지 않게)

    private final ReminderRepository reminderRepository;
    private final NotificationPreferenceRepository notificationPreferenceRepository;
    private final PushSendService pushSendService;
    private final ReminderDeliveryRecorder recorder;
    private final MealRepository mealRepository;
    private final MeasurementPause measurementPause;
    private final Clock clock;

    // 100개씩 끊어 읽되, 밀린 알림이 남아 있으면 같은 바퀴에서 이어서 보낸다 (부하 테스트 be #211:
    // 1000명이 같은 시각이면 100개씩 30초마다라서 마지막 사람이 약 5분 늦었다)
    public void dispatchDue() {
        Instant now = clock.instant();      // 「이 시각까지 보낼 것」 기준 — 바퀴 안에서는 그대로
        Instant stopAt = now.plus(ROUND_LIMIT);
        Instant afterDue = Instant.EPOCH;   // 읽은 곳 표시 (보낼 시각, id) — 처음엔 맨 앞
        long afterId = 0L;
        while (true) {
            List<Reminder> due = reminderRepository.findDueAfter(
                    ReminderStatus.SCHEDULED, now, afterDue, afterId, BATCH);
            for (Reminder reminder : due) {
                Instant at = clock.instant();   // 이 건을 보는 시각 (바퀴가 길어도 sent_at이 실제 시각)
                if (!at.isBefore(stopAt)) {
                    return;                     // 이번 바퀴 20초가 다 됨 — 묶음 중간이라도 바로 끊는다.
                                                // 못 보낸 건 SCHEDULED라 다음 바퀴에 그대로 읽힌다
                }
                try {
                    if (!recorder.claimDue(reminder.getId(), now, at.plus(CLAIM_FOR))) {
                        continue;               // 다른 서버가 보내는 중이거나, 그사이 상태가 바뀜
                    }
                    dispatch(reminder, at);
                } catch (Exception e) {
                    // 한 사람 것이 실패해도 다음 사람 알림은 계속 보낸다
                    log.warn("[알림] {} 처리 실패: {}", reminder.getId(), e.getClass().getSimpleName());
                }
            }
            if (due.size() < BATCH.max()) {
                return;                         // 밀린 게 더 없다 → 이번 바퀴 끝
            }
            Reminder last = due.getLast();
            afterDue = last.dueAt();
            afterId = last.getId();
        }
    }

    public void renotifyDue() {
        Instant now = clock.instant();
        for (Reminder reminder : reminderRepository.findRenotifyDue(
                now.minus(RENOTIFY_AFTER), now.minus(RENOTIFY_MAX_AGE), BATCH)) {
            try {
                if (!recorder.claimRenotify(reminder.getId(), now, now.plus(CLAIM_FOR))) {
                    continue;
                }
                // 첫 알림 뒤 입원·다른 상황·출산·졸업으로 바뀌었으면 재알림도 안 보내고 닫는다 (첫 알림과 같은 규칙)
                if (!measurementPause.allowsMeasurement(reminder.getUser().getId())) {
                    recorder.recordRenotified(reminder.getId(), now, false);
                    continue;
                }
                PushDeliveryResponse result = pushSendService.sendToUser(
                        reminder.getUser().getId(), ReminderMessages.renotify(reminder));
                recorder.recordRenotified(reminder.getId(), now, result.sentCount() > 0);
            } catch (Exception e) {
                log.warn("[알림] {} 재알림 실패: {}", reminder.getId(), e.getClass().getSimpleName());
            }
        }
    }

    private void dispatch(Reminder reminder, Instant now) {
        Long userId = reminder.getUser().getId();
        if (!measurementEnabled(userId) || !measurementPause.allowsMeasurement(userId)) {
            recorder.recordTurnedOff(reminder.getId());
            return;
        }
        PushDeliveryResponse result = pushSendService.sendToUser(userId, ReminderMessages.push(reminder, mealStartedAt(reminder)));
        if (result.sentCount() > 0) {
            recorder.recordSent(reminder.getId(), now);
            return;
        }
        if (result.failedCount() > 0 && now.isBefore(reminder.dueAt().plus(RETRY_WINDOW))) {
            recorder.release(reminder.getId());  // 잡은 표시를 풀고
            return;                              // SCHEDULED로 두면 다음 바퀴에 다시 시도한다
        }
        recorder.recordNoDevice(reminder.getId(), now);
    }

    // 문구에 넣을 식사 시작 시각 — 식사가 없는 알림(공복·자기 전)이면 null
    private Instant mealStartedAt(Reminder reminder) {
        if (reminder.getMealId() == null) {
            return null;
        }
        return mealRepository.findById(reminder.getMealId()).map(Meal::getStartedAt).orElse(null);
    }

    // 설정 줄이 없으면 켜진 것으로 (DDL 기본값 true와 같게)
    private boolean measurementEnabled(Long userId) {
        return notificationPreferenceRepository.findByUserId(userId)
                .map(NotificationPreference::isMeasurementEnabled)
                .orElse(true);
    }
}
