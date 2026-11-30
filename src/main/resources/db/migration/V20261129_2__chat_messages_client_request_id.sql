-- 당당이 같은 질문 두 번 처리 막기 (#174)
-- 앱이 질문마다 정한 번호(clientRequestId)를 질문 줄과 답 줄에 같이 남긴다
-- 같은 번호로 다시 오면 AI를 다시 부르지 않고 남긴 질문·답을 돌려준다 (오늘 횟수도 안 셈)
-- null = 번호 없이 보낸 질문 (지금처럼). 사용자·번호·역할(질문/답)마다 한 줄
ALTER TABLE chat_messages ADD COLUMN client_request_id VARCHAR(64);

CREATE UNIQUE INDEX uq_chat_messages_client_request
    ON chat_messages (user_id, client_request_id, role)
    WHERE client_request_id IS NOT NULL;
