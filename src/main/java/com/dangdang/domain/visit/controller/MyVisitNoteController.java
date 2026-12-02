package com.dangdang.domain.visit.controller;

import com.dangdang.domain.visit.dto.response.MyVisitNotePageResponse;
import com.dangdang.domain.visit.service.VisitNoteService;
import com.dangdang.global.common.BaseResponse;
import com.dangdang.global.security.AuthPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@Tag(name = "Visit", description = "진료 일정 API")
@RestController
@RequestMapping("/api/me/visit-notes")
@RequiredArgsConstructor
public class MyVisitNoteController {

    private final VisitNoteService visitNoteService;

    @Operation(
            summary = "[ 사용자 | 토큰 O | 내 진료 메모 모아 보기 ]",
            description =
                    """
                    **Parameters** size(기본 20, 1~100), cursorAt·cursorId(다음 페이지일 때만, 둘 다 같이)
                    **Returns** items[]{noteId, visitId, visitDate(한국 날짜, 미정이면 null), careSiteName(병원 이름, 안 골랐으면 null), content, createdAt, aiExtract(AI 정리 결과가 있으면 true, 목록의 'AI 정리' 배지용)} + hasNext·nextCursorAt·nextCursorId.
                    메모 만든 시각 최신순. 지운 메모·지운 일정·남의 메모는 빠짐. 없으면 items=[]. 다음 페이지는 받은 nextCursorAt·nextCursorId를 cursorAt·cursorId로 그대로 보냄.
                    커서를 하나만 보내면 VISIT_40004
                    """)
    @GetMapping
    public ResponseEntity<BaseResponse<MyVisitNotePageResponse>> myNotes(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam(required = false) Instant cursorAt,   // 첫 페이지면 안 보냄
            @RequestParam(required = false) Long cursorId,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok(BaseResponse.success(200, "내 진료 메모 조회에 성공했습니다.",
                visitNoteService.myNotes(principal.userId(), cursorAt, cursorId, size)));
    }
}
