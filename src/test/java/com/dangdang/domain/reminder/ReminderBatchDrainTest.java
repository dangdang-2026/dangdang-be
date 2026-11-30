package com.dangdang.domain.reminder;

import com.dangdang.domain.push.enums.PushSendResult;
import com.dangdang.domain.reminder.scheduler.ReminderScheduler;
import com.dangdang.support.ReminderTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

// 같은 시각에 알림이 몰릴 때 (부하 테스트 be #211). 시계는 13:00 고정
class ReminderBatchDrainTest extends ReminderTestBase {

    @Autowired ReminderScheduler scheduler;

    private int countStatus(String status) {
        return jdbc.queryForObject("SELECT count(*) FROM reminders WHERE status = ?", Integer.class, status);
    }

    // 250개를 한 번에 넣는다 (reminderAt을 250번 부르면 느려서 SQL로)
    private void dueReminders(Long userId, int count) {
        jdbc.update("""
                INSERT INTO reminders (user_id, slot, scheduled_at, status)
                SELECT ?, 'FASTING', ?, 'SCHEDULED' FROM generate_series(1, ?)
                """, userId, java.sql.Timestamp.from(NOW), count);
    }

    @Test
    void 백_개가_넘게_밀려도_한_바퀴에_다_보낸다() {
        subscribe(jisuId, ENDPOINT);
        dueReminders(jisuId, 250);

        scheduler.run();

        assertThat(countStatus("SENT")).isEqualTo(250);
        assertThat(fakeSender.sent).hasSize(250);
    }

    @Test
    void 푸시_서버가_잠깐_실패한_알림은_같은_바퀴에_다시_보내지_않는다() {
        subscribe(jisuId, ENDPOINT);
        fakeSender.answers.put(ENDPOINT, PushSendResult.FAILED);   // 5분 동안 다시 시도할 대상 → SCHEDULED로 남는다
        dueReminders(jisuId, 150);

        scheduler.run();

        assertThat(countStatus("SCHEDULED")).isEqualTo(150);
        assertThat(fakeSender.sent).hasSize(150);                   // 한 번씩만 (무한히 다시 읽지 않는다)
    }
}
