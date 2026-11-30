package com.dangdang.domain.chat.entity;

import com.dangdang.domain.chat.enums.ChatKind;
import com.dangdang.domain.chat.enums.ChatRole;
import com.dangdang.domain.user.entity.User;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

@Entity
@Table(name = "chat_messages")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ChatMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private ChatRole role;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ChatKind kind;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String content;

    @JdbcTypeCode(SqlTypes.JSON)             // DB 칸이 JSONB라서
    private ChatPayload payload;

    private Boolean helpful;                 // 도움이 됐나요 (ASK-08)

    @Column(length = 40)
    private String requestId;

    @Column(length = 30)
    private String promptVersion;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    // 앱이 질문마다 정한 번호 (#174). 질문 줄과 그 답 줄에 같이 남김. 같은 번호로 다시 오면 남긴 답을 돌려줌
    @Column(length = 64)
    private String clientRequestId;

    public static ChatMessage question(User user, String content, Instant now) {
        return of(user, ChatRole.USER, ChatKind.QUESTION, content, null, null, null, now);
    }

    public static ChatMessage answer(User user, ChatKind kind, String content, ChatPayload payload,
                                     String requestId, String promptVersion, Instant now) {
        return of(user, ChatRole.ASSISTANT, kind, content, payload, requestId, promptVersion, now);
    }

    private static ChatMessage of(User user, ChatRole role, ChatKind kind, String content, ChatPayload payload,
                                  String requestId, String promptVersion, Instant now) {
        ChatMessage m = new ChatMessage();
        m.user = user;
        m.role = role;
        m.kind = kind;
        m.content = content;
        m.payload = payload;
        m.requestId = requestId;
        m.promptVersion = promptVersion;
        m.createdAt = now;
        return m;
    }

    public void rate(boolean helpful) {
        this.helpful = helpful;
    }

    // 저장하기 전에 앱이 보낸 질문 번호를 붙임 (null이면 그대로) — 같은 번호의 질문·답을 다시 찾을 때 씀 (#174)
    public ChatMessage forRequest(String clientRequestId) {
        this.clientRequestId = clientRequestId;
        return this;
    }
}
