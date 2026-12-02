package com.dangdang.domain.visit.repository;

import java.time.Instant;

// 병원 하나의 「다음 진료」 = 그 병원에 다가오는 진료 중 가장 빠른 시각 (병원 목록 응답 nextVisitAt용)
public interface CareSiteNextVisit {
    Long getCareSiteId();

    Instant getNextVisitAt();
}
