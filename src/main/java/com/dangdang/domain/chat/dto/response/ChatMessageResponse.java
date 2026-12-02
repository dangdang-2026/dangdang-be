package com.dangdang.domain.chat.dto.response;

import com.dangdang.domain.chat.entity.ChatMessage;
import com.dangdang.domain.chat.entity.ChatPayload;
import com.dangdang.domain.chat.enums.ChatKind;
import com.dangdang.domain.chat.enums.ChatUnknownReason;
import com.dangdang.domain.chat.enums.ChatRole;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

public record ChatMessageResponse(
        @Schema(example = "12") Long id,
        @Schema(example = "ASSISTANT") ChatRole role,
        @Schema(description = "화면이 그릴 종류", example = "RECORDS") ChatKind kind,
        @Schema(example = "요청하신 기록이에요.") String content,
        @Schema(description = "RECORDS일 때 기록 카드 (Spring이 센 숫자)") ChatPayload.RecordsCard records,
        @Schema(description = "QUESTION_DRAFT일 때 물어볼 말 초안") String questionDraft,
        @Schema(description = "INFO일 때 출처") List<ChatPayload.Source> sources,
        @Schema(description = "RISK·DOSE일 때 전화 버튼 CALL_HOSPITAL · CALL_119 · CALL_109 · CALL_1577_0199 · CALL_112 · CALL_1366")
        List<String> actions,
        @Schema(description = "RISK일 때 위급 안내 틀 {type URGENT·HYPO·MIND·SAFETY, title, warning(빨간 「…바로 119」 줄)}. "
                + "content는 본문만. 예전 대화는 null")
        ChatPayload.Risk risk,
        @Schema(description = "UNKNOWN일 때 이유. 버튼 고르기용 JUDGMENT · NO_SOURCE · CHITCHAT · RUDE · OFF_TOPIC · "
                + "NO_CONSENT · DISTRESS · APP_HELP · ABOUT (예전 대화는 null)", example = "RUDE",
                allowableValues = {"JUDGMENT", "NO_SOURCE", "CHITCHAT", "RUDE", "OFF_TOPIC", "NO_CONSENT", "DISTRESS",
                        "APP_HELP", "ABOUT"})
        ChatUnknownReason reason,
        @Schema(description = "도움이 됐나요 (안 눌렀으면 null)") Boolean helpful,
        @Schema(description = "QUESTION_DRAFT 답을 진료 질문에 담았으면 true → 「진료 질문에 추가함」 (#205). 다른 종류는 false")
        boolean addedToVisit,
        Instant createdAt) {

    // 목록이 아닌 곳(답 생성·평가)에서는 아직 담김 여부를 따지지 않음 → false
    public static ChatMessageResponse from(ChatMessage m) {
        return from(m, false);
    }

    public static ChatMessageResponse from(ChatMessage m, boolean addedToVisit) {
        ChatPayload p = m.getPayload();
        return new ChatMessageResponse(m.getId(), m.getRole(), m.getKind(), m.getContent(),
                p == null ? null : p.records(),
                p == null ? null : p.questionDraft(),
                p == null ? null : p.sources(),
                p == null ? null : p.actions(),
                p == null ? null : p.risk(),
                p == null ? null : p.reason(),
                m.getHelpful(), addedToVisit, m.getCreatedAt());
    }
}
