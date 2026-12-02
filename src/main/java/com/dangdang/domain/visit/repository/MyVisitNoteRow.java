package com.dangdang.domain.visit.repository;

import java.time.Instant;

// 내 진료 메모 모아 보기 한 줄 = 메모 하나 + 그 진료의 날짜·병원 이름 (GET /api/me/visit-notes)
public interface MyVisitNoteRow {
    Long getNoteId();

    Long getVisitId();

    Instant getVisitAt();       // 진료 날짜·시각. 미정이면 null

    String getCareSiteName();   // 병원 이름. 병원을 안 골랐으면 null (지운 병원이어도 이름은 보여 줌)

    String getContent();        // 메모 내용 (적은 그대로)

    Instant getCreatedAt();     // 메모 만든 시각

    Boolean getAiExtract();     // AI 정리 결과가 있는지 (있으면 true, 정리한 적 없으면 false)
}
