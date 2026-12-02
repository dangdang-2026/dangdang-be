package com.dangdang.domain.reminder;

import com.dangdang.domain.push.enums.PushSendResult;
import com.dangdang.domain.reminder.scheduler.ReminderScheduler;
import com.dangdang.support.ReminderTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Duration;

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

    // 푸시가 느려서(한 건에 3초) 한 바퀴 20초가 다 차면, 묶음 중간이라도 거기서 끊는다.
    // 못 보낸 건 SCHEDULED로 남아 다음 바퀴에 그대로 읽힌다 (ROUND_LIMIT 20초).
    // 발송이 병렬(be #218)이라 정확한 개수는 스레드 스케줄링을 타므로 "일부만 보내고 나머지는 남는다"만 본다
    @Test
    void 푸시가_느려_한_바퀴_20초가_차면_거기서_끊고_나머지는_다음_바퀴로_남긴다() {
        subscribe(jisuId, ENDPOINT);
        fakeSender.onSend = () -> clock.advance(Duration.ofSeconds(3));   // 발송 한 건에 3초 걸린다고 치자
        dueReminders(jisuId, 100);

        scheduler.run();

        int sent = countStatus("SENT");
        assertThat(sent).isBetween(1, 99);                            // 적어도 하나는 보내고, 100개를 다 보내진 않는다
        assertThat(fakeSender.sent).hasSize(sent);                    // 보낸 수와 발송 호출 수가 같다
        assertThat(countStatus("SCHEDULED")).isEqualTo(100 - sent);   // 나머지는 손도 안 댄 SCHEDULED
    }
}
