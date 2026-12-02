package com.dangdang.domain.visit.dto.response;

import com.dangdang.domain.visit.repository.MyVisitNoteRow;
import com.dangdang.global.common.KoreanTime;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

// 내 진료 메모 모아 보기 한 페이지 응답 (커서 방식)
// 다음 페이지는 nextCursorAt, nextCursorId 를 그대로 cursorAt, cursorId 로 보내면 됨
public record MyVisitNotePageResponse(
        List<Item> items,              // 이번 페이지 메모들 (만든 시각 최신순)
        boolean hasNext,               // 더 있는지
        Instant nextCursorAt,          // 다음 요청에 보낼 커서 (없으면 null)
        Long nextCursorId) {

    // 메모 한 줄 + 그 진료의 날짜·병원 이름
    public record Item(
            Long noteId,
            Long visitId,
            LocalDate visitDate,       // 진료 날짜(한국). 미정이면 null
            String careSiteName,       // 병원 이름 (안 골랐으면 null)
            String content,
            Instant createdAt,
            boolean aiExtract) {       // AI 정리 결과가 있는지 (목록의 'AI 정리' 배지용)
    }

    // fetched = DB에서 size + 1개 요청해서 받은 결과. 넘치면 다음 페이지가 있음
    public static MyVisitNotePageResponse of(List<MyVisitNoteRow> fetched, int size) {
        boolean hasNext = fetched.size() > size;
        List<MyVisitNoteRow> page = hasNext ? fetched.subList(0, size) : fetched;

        List<Item> items = page.stream()
                .map(r -> new Item(r.getNoteId(), r.getVisitId(),
                        r.getVisitAt() == null ? null : KoreanTime.dateOf(r.getVisitAt()),
                        r.getCareSiteName(), r.getContent(), r.getCreatedAt(),
                        Boolean.TRUE.equals(r.getAiExtract())))
                .toList();
        if (!hasNext) {
            return new MyVisitNotePageResponse(items, false, null, null);
        }
        MyVisitNoteRow last = page.get(page.size() - 1);   // 이번 페이지 마지막 메모 = 다음 커서
        return new MyVisitNotePageResponse(items, true, last.getCreatedAt(), last.getNoteId());
    }
}
