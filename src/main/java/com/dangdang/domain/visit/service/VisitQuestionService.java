package com.dangdang.domain.visit.service;

import com.dangdang.domain.card.entity.ContentCard;
import com.dangdang.domain.card.enums.CardStatus;
import com.dangdang.domain.card.repository.ContentCardRepository;
import com.dangdang.domain.chat.entity.ChatMessage;
import com.dangdang.domain.chat.enums.ChatKind;
import com.dangdang.domain.chat.repository.ChatMessageRepository;
import com.dangdang.domain.user.service.SensitiveConsentGuard;
import com.dangdang.domain.visit.dto.request.VisitQuestionCreateRequest;
import com.dangdang.domain.visit.dto.response.VisitQuestionDeleteResponse;
import com.dangdang.domain.visit.dto.response.VisitQuestionResponse;
import com.dangdang.domain.visit.entity.Visit;
import com.dangdang.domain.visit.entity.VisitQuestion;
import com.dangdang.domain.visit.exception.VisitErrorCode;
import com.dangdang.domain.visit.repository.VisitQuestionRepository;
import com.dangdang.domain.visit.enums.QuestionSource;
import com.dangdang.global.exception.CustomException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

// 진료 질문. 모든 요청에서 먼저 일정이 내 것(삭제 안 된 것)인지 확인함
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class VisitQuestionService {

    private final VisitQuestionRepository visitQuestionRepository;
    private final VisitService visitService;
    private final ChatMessageRepository chatMessageRepository;
    private final Clock clock;
    private final SensitiveConsentGuard sensitiveConsentGuard;
    private final ContentCardRepository contentCardRepository;
    private final TransactionTemplate transactionTemplate;

    // 등록 결과. created로 응답 상태(201 새로 담음 / 200 이미 담겨 있던 질문)를 정함. 몸통은 question 그대로 내보냄
    public record CreateResult(VisitQuestionResponse question, boolean created) {
    }

    // 목록: 정렬 순서 → 먼저 만든 순. 없으면 []
    public List<VisitQuestionResponse> list(Long userId, Long visitId) {
        visitService.findMine(userId, visitId);
        return visitQuestionRepository.findAllByVisitIdAndDeletedAtIsNullOrderBySortOrderAscIdAsc(visitId).stream()
                .map(VisitQuestionResponse::from)
                .toList();
    }

    // 등록. source는 클라이언트가 글자로 정하지 않는다
    // chatMessageId가 오면 내 대화 중 「물어볼 말 정리」(QUESTION_DRAFT) 답인지 확인하고 CHATBOT, 아니면 USER
    // cardId가 오면 올라가 있는 카드의 질문 중 하나와 같은지 확인하고 CARD, 아니면 USER (U-28)
    // 정렬 순서를 안 보내면 맨 뒤 = 지금 가장 큰 정렬 순서 + 1 (개수로 정하면 앞 질문이 10처럼 큰 값일 때 그 앞에 끼어듦)
    // 같은 진료에 같은 출처(카드·당당이 메시지) + 같은 내용을 두 번 담으면 새로 안 만들고 이미 있던 질문을 돌려줌(created=false → 200)
    //   버튼 두 번·재시도·기기 2대 레이스는 유니크 인덱스가 막고, 걸리면 먼저 저장된 질문을 다시 읽어 돌려줌 (리포트 저장과 같은 방식)
    // 트랜잭션은 안쪽 execute로만: 유니크 인덱스에 걸려 롤백돼도 바깥에서 먼저 저장된 줄을 다시 읽을 수 있어야 해서 (클래스 readOnly 트랜잭션은 끔)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CreateResult create(Long userId, Long visitId, VisitQuestionCreateRequest req) {
        String content = req.trimmedContent();
        try {
            return transactionTemplate.execute(status -> {
                sensitiveConsentGuard.require(userId);   // 건강정보 동의가 없으면 403
                // 일정 줄을 FOR SHARE로 잡는다 → 일정·병원 지우기와 겹쳐도 지운 일정에 살아 있는 질문·메모가 남지 않는다
                Visit visit = visitService.findMineForShare(userId, visitId);

                // 출처 판정: 초안·카드와 글이 같을 때만 CHATBOT·CARD, 고쳐 적었으면 USER (PR #120 리뷰: 아무 글이나 꾸미지 못하게)
                ChatMessage draft = null;
                ContentCard card = null;
                QuestionSource source = QuestionSource.USER;
                if (req.chatMessageId() != null) {
                    ChatMessage found = chatMessageRepository.findByIdAndUserId(req.chatMessageId(), userId)
                            .filter(m -> m.getKind() == ChatKind.QUESTION_DRAFT)
                            .orElseThrow(() -> new CustomException(VisitErrorCode.CHAT_DRAFT_NOT_FOUND));
                    if (matchesDraft(found, content)) {
                        source = QuestionSource.CHATBOT;
                        draft = found;
                    }
                } else if (req.cardId() != null) {
                    // 올라가 있는 카드만 (내려간 카드·쓰는 중 카드는 사용자 화면에 「물어볼 것에 적기」가 없음)
                    // 공유 잠금으로 읽어서, 운영자가 그 카드를 내리는 중이면 끝난 뒤의 상태를 보고 막는다 (소식 걸기와 같음)
                    ContentCard found = contentCardRepository.findByIdForShare(req.cardId())
                            .filter(c -> CardStatus.LIVE.contains(c.getStatus()))
                            .orElseThrow(() -> new CustomException(VisitErrorCode.CARD_NOT_FOUND));
                    if (matchesCard(found, content)) {
                        source = QuestionSource.CARD;
                        card = found;
                    }
                }

                // 중복 선검사: 같은 출처+내용이 이미 담겨 있으면 그걸 돌려줌 (200)
                Optional<VisitQuestion> existing = findDuplicate(visitId, card, draft, content);
                if (existing.isPresent()) {
                    return new CreateResult(VisitQuestionResponse.from(existing.get()), false);
                }

                int sortOrder = req.sortOrder() != null ? req.sortOrder() : nextSortOrder(visitId);
                VisitQuestion question = switch (source) {
                    case CHATBOT -> VisitQuestion.ofChatbot(visit, content, sortOrder, draft);
                    case CARD -> VisitQuestion.ofCard(visit, content, sortOrder, card);
                    case USER -> VisitQuestion.ofUser(visit, content, sortOrder);
                };
                VisitQuestion saved = visitQuestionRepository.saveAndFlush(question);
                return new CreateResult(VisitQuestionResponse.from(saved), true);
            });
        } catch (DataIntegrityViolationException e) {
            // 중복 레이스: 유니크 인덱스가 막음 → 먼저 저장된 질문을 다시 읽어 200으로 돌려줌 (다른 제약 위반이면 그대로 던짐)
            return reReadDuplicate(visitId, req, content)
                    .map(question -> new CreateResult(question, false))
                    .orElseThrow(() -> e);
        }
    }

    // 같은 출처(카드·당당이 메시지) + 같은 내용의 살아 있는 질문 찾기. USER(출처 매칭 안 됨)면 중복 검사 안 함
    private Optional<VisitQuestion> findDuplicate(Long visitId, ContentCard card, ChatMessage draft, String content) {
        if (card != null) {
            return visitQuestionRepository.findLiveByCardAndContent(visitId, card.getId(), content);
        }
        if (draft != null) {
            return visitQuestionRepository.findLiveByChatMessageAndContent(visitId, draft.getId(), content);
        }
        return Optional.empty();
    }

    // 레이스로 롤백된 뒤 먼저 저장된 질문을 새 트랜잭션에서 다시 읽음 (유니크 인덱스는 출처가 매칭됐을 때만 걸리므로 요청의 cardId·chatMessageId로 바로 찾음)
    private Optional<VisitQuestionResponse> reReadDuplicate(Long visitId, VisitQuestionCreateRequest req, String content) {
        return transactionTemplate.execute(status -> {
            if (req.cardId() != null) {
                return visitQuestionRepository.findLiveByCardAndContent(visitId, req.cardId(), content)
                        .map(VisitQuestionResponse::from);
            }
            if (req.chatMessageId() != null) {
                return visitQuestionRepository.findLiveByChatMessageAndContent(visitId, req.chatMessageId(), content)
                        .map(VisitQuestionResponse::from);
            }
            return Optional.empty();
        });
    }

    // 삭제 (soft delete). 이미 지운 질문을 또 지우면 처음 지운 시각으로 200 (명세: 여러 번 해도 같은 결과)
    // 다른 일정의 질문이거나 없는 질문이면 404
    @Transactional
    public VisitQuestionDeleteResponse delete(Long userId, Long visitId, Long questionId) {
        visitService.findMine(userId, visitId);
        VisitQuestion question = visitQuestionRepository.findByIdAndVisitIdForUpdate(questionId, visitId)
                .orElseThrow(() -> new CustomException(VisitErrorCode.QUESTION_NOT_FOUND));
        question.delete(clock.instant());   // 변경 감지로 트랜잭션 끝날 때 반영됨
        return VisitQuestionDeleteResponse.from(question);
    }

    // 초안 전체이거나 초안의 한 줄(앞의 「-」 「•」 「1.」 같은 머리표는 뺌)과 글자가 같으면 당당이 질문으로 본다 (띄어쓰기 여러 칸은 한 칸으로)
    static boolean matchesDraft(ChatMessage draft, String content) {
        String draftText = draft.getPayload() == null ? null : draft.getPayload().questionDraft();
        if (draftText == null || draftText.isBlank()) {
            return false;
        }
        String target = normalize(content);
        if (normalize(draftText).equals(target)) {
            return true;
        }
        for (String line : draftText.split("\\R")) {
            if (normalize(line.replaceFirst("^\\s*(?:[-•·*]|\\d+[.)])\\s*", "")).equals(target)) {
                return true;
            }
        }
        return false;
    }

    // 카드 질문 중 하나와 글자가 같으면 카드 질문으로 본다 (앞뒤 공백, 띄어쓰기 여러 칸 차이는 봐줌)
    static boolean matchesCard(ContentCard card, String content) {
        String target = normalize(content);
        return card.getQuestions().stream()
                .anyMatch(q -> q != null && normalize(q).equals(target));
    }

    private static String normalize(String text) {
        return text.strip().replaceAll("\\s+", " ");
    }

    // 맨 뒤 정렬 순서. 가장 큰 값이 int 끝이면 +1 하면 음수가 되니 그대로 씀 (같은 값이면 먼저 만든 순이라 그래도 맨 뒤)
    private int nextSortOrder(Long visitId) {
        int max = visitQuestionRepository.findMaxSortOrder(visitId);
        return max == Integer.MAX_VALUE ? max : max + 1;
    }
}
