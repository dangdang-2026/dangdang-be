-- 진료 질문에 출처 메시지(당당이 「물어볼 말 정리」 답)를 남긴다 — 챗봇 답에서 담은 질문이 어느 대화에서 왔는지 (#205)
-- 메시지 줄은 지우지 않지만, 혹시 지워져도 질문은 남게 SET NULL (source_card_id와 같은 규칙)
ALTER TABLE visit_questions ADD COLUMN chat_message_id BIGINT REFERENCES chat_messages(id) ON DELETE SET NULL;

-- 대화 번호는 CHATBOT 질문에만 (메시지 줄이 지워져 null이 되는 건 괜찮음)
ALTER TABLE visit_questions ADD CONSTRAINT visit_questions_chat_message_check
    CHECK (chat_message_id IS NULL OR source = 'CHATBOT');

-- 유니크 인덱스를 걸기 전에, 지금까지 쌓인 카드 질문 중복을 먼저 정리한다 (중복 막기가 없던 동안 버튼 두 번·재시도로 쌓인 것)
-- 같은 진료 · 같은 카드 · 같은 내용이면 가장 먼저 만든 하나만 남기고 나머지는 지움 표시 (soft delete)
UPDATE visit_questions q
SET deleted_at = now()
WHERE q.deleted_at IS NULL
  AND q.source_card_id IS NOT NULL
  AND EXISTS (
      SELECT 1 FROM visit_questions o
      WHERE o.deleted_at IS NULL
        AND o.visit_id = q.visit_id
        AND o.source_card_id = q.source_card_id
        AND o.content = q.content
        AND o.id < q.id);

-- 같은 진료에 같은 카드 + 같은 내용 질문을 두 번 담지 못하게 (지운 질문은 빼고 셈)
CREATE UNIQUE INDEX ux_visit_questions_card_content
    ON visit_questions (visit_id, source_card_id, content)
    WHERE deleted_at IS NULL AND source_card_id IS NOT NULL;

-- 같은 진료에 같은 당당이 메시지 + 같은 내용 질문을 두 번 담지 못하게 (chat_message_id는 새 칸이라 기존 중복 없음)
CREATE UNIQUE INDEX ux_visit_questions_chat_content
    ON visit_questions (visit_id, chat_message_id, content)
    WHERE deleted_at IS NULL AND chat_message_id IS NOT NULL;
