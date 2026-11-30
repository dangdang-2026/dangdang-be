# 부하 테스트 (be #211)

두 가지를 잰다.

1. 혈당 저장 API의 응답 시간 (p95) — Gatling
2. 같은 시각에 몰린 알림의 발송 지연 (p50/p95/max) — SQL로 `sent_at - scheduled_at`

> 로컬이나 부하 테스트 전용 DB에서만 돌린다. 운영(dang-dang.site) DB에는 절대 돌리지 않는다.

## 준비

- 부하 테스트용 DB를 따로 둔다 (예: `dangdang_load`).
- 앱을 그 DB로 띄운다. 알림 발송은 `PUSH_SENDER=log`로 둬서 실제 FCM·Apple을 부르지 않고 로그만 남긴다.
- 아래 예시는 앱이 `localhost:8081`에 떠 있다고 본다. 주소가 다르면 `-DbaseUrl=`로 바꾼다.

## 1) 혈당 저장 p95

```bash
# 회원 1000명 + 시험 기기 + SENSITIVE 동의
psql "$LOAD_DB_URL" -f loadtest/seed_users.sql

# 로그인 → 혈당 10번 저장 → 목록 (기본 localhost:8081, 비밀번호 abcd1234)
./gradlew gatlingRun -DbaseUrl=http://localhost:8081
# 사람 수·램프 조절: -Dusers=200 -DrampSeconds=60
```

끝나면 Gatling이 찍어 주는 리포트 경로(`build/reports/gatling/...`)에서 p95와 실패율을 본다.

## 2) 알림 지연

```bash
psql "$LOAD_DB_URL" -f loadtest/seed_users.sql          # (1에서 이미 넣었으면 생략)
psql "$LOAD_DB_URL" -f loadtest/seed_due_reminders.sql  # 1000명에게 「1분 뒤」 공복 알림을 같은 시각으로 예약

# 스케줄러가 30초마다 도니 1~3분 기다린 뒤
psql "$LOAD_DB_URL" -f loadtest/reminder_delay.sql      # total/sent/waiting + p50/p95/max(초)
```

`waiting`이 0이면 그 바퀴에 밀린 알림을 다 보냈다는 뜻이다.

## 정리

```bash
psql "$LOAD_DB_URL" -f loadtest/cleanup.sql   # 부하 회원 삭제 → 혈당·알림·구독·동의도 CASCADE로 같이 지워짐
```

## 지연 숫자를 읽을 때 (중요)

여기서 재는 알림 지연은 `PUSH_SENDER=log` 기준이다. 발송 한 건이 거의 0초라서, 1000명이 몰려도 한 바퀴(20초) 안에 다 나간다.

운영(`webpush`)은 건마다 FCM·Apple을 기다려서 건당 100~300ms가 걸린다. 그러면 20초 바퀴에 70~200건만 나가고, 같은 시각에 1000명이면 바퀴를 여러 번 돌아야 해서 마지막 사람은 몇 분 늦을 수 있다. 그래서 이 숫자를 운영 지연으로 읽으면 안 된다.

운영 기준으로 발송을 병렬화하고, 부하 테스트의 가짜 발송에도 건당 지연을 넣어 다시 재는 일은 #218에서 한다.
