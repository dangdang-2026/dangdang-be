package com.dangdang.load;

import io.gatling.javaapi.core.ScenarioBuilder;
import io.gatling.javaapi.core.Simulation;
import io.gatling.javaapi.http.HttpProtocolBuilder;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.gatling.javaapi.core.CoreDsl.*;
import static io.gatling.javaapi.http.HttpDsl.*;

// 혈당 저장 부하 테스트 (개발 계획 M6 「Gatling — 혈당 저장 p95」, be #211)
// 사람마다: 로그인 1번 → 혈당 저장을 10번 (사이에 1~3초 쉼) → 목록 1번
// 실행: ./gradlew gatlingRun --simulation com.dangdang.load.ReadingSaveSimulation
// 바꾸기: -DbaseUrl=http://localhost:8081 -Dusers=200 -DrampSeconds=60 (개발 서버는 -Dpassword=… H⓪)
public class ReadingSaveSimulation extends Simulation {

    static final String BASE_URL = System.getProperty("baseUrl", "http://localhost:8081");
    static final String PASSWORD = System.getProperty("password", "abcd1234");   // 로컬 시험용 기본값. 개발 서버는 H⓪에서 만든 임의 비밀번호
    static final int USERS = Integer.getInteger("users", 200);           // loadtest/seed_users.sql로 만든 수 이하
    static final int RAMP_SECONDS = Integer.getInteger("rampSeconds", 60);
    static final int SAVES_PER_USER = 10;
    static final String TODAY = LocalDate.now(ZoneId.of("Asia/Seoul")).toString();

    // load-0001@load.test … 순서대로 한 사람씩
    Iterator<Map<String, Object>> users = IntStream.rangeClosed(1, USERS)
            .mapToObj(i -> Map.<String, Object>of("email", "load-%04d@load.test".formatted(i)))
            .iterator();

    // 저장할 때마다 다른 값 · 잰 시각은 「지금」보다 조금 앞 (@PastOrPresent)
    Iterator<Map<String, Object>> readings = Stream.generate(() -> Map.<String, Object>of(
            "value", ThreadLocalRandom.current().nextInt(70, 200),
            "measuredAt", Instant.now().minusSeconds(60).toString(),
            "type", ThreadLocalRandom.current().nextBoolean() ? "FASTING" : "POST_MEAL"
    )).iterator();

    HttpProtocolBuilder protocol = http.baseUrl(BASE_URL)
            .contentTypeHeader("application/json")
            .acceptHeader("application/json");   // 로그인하면 ACCESS_TOKEN 쿠키가 생기고, Gatling이 사람마다 따로 들고 다닌다

    ScenarioBuilder scenario = scenario("혈당 저장")
            .feed(users)
            .exec(http("로그인").post("/api/auth/login")
                    .body(StringBody("{\"email\":\"#{email}\",\"password\":\"" + PASSWORD + "\"}"))
                    .check(status().is(200)))
            .repeat(SAVES_PER_USER).on(
                    feed(readings),
                    exec(http("혈당 저장").post("/api/readings")
                            .body(StringBody("{\"value\":#{value},\"measuredAt\":\"#{measuredAt}\",\"readingType\":\"#{type}\"}"))
                            .check(status().is(201))),
                    pause(Duration.ofSeconds(1), Duration.ofSeconds(3)))
            .exec(http("혈당 목록").get("/api/readings")
                    .queryParam("from", TODAY).queryParam("to", TODAY)       // 기록 탭 첫 화면 (오늘)
                    .check(status().is(200)));

    {
        setUp(scenario.injectOpen(rampUsers(USERS).during(Duration.ofSeconds(RAMP_SECONDS))))
                .protocols(protocol)
                .assertions(
                        details("혈당 저장").responseTime().percentile(95.0).lt(500),   // p95 0.5초 안
                        global().failedRequests().percent().lt(1.0));                   // 실패 1% 미만
    }
}
