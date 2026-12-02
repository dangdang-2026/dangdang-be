package com.dangdang.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

// 테스트에서 "지금"을 마음대로 옮기는 시계.
// 발송을 병렬로 돌리는 테스트(be #218)에서 여러 스레드가 advance·instant를 함께 불러 synchronized로 묶는다
public class MutableClock extends Clock {

    private Instant now;
    private final ZoneId zone;

    public MutableClock(Instant now, ZoneId zone) {
        this.now = now;
        this.zone = zone;
    }

    public synchronized void set(Instant now) {
        this.now = now;
    }

    // 시간이 흐른 것처럼 앞으로 옮긴다 (예: 발송 한 건에 몇 초 걸린 셈 치기)
    public synchronized void advance(Duration by) {
        this.now = this.now.plus(by);
    }

    @Override
    public synchronized Instant instant() {
        return now;
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return new MutableClock(now, zone);
    }
}
