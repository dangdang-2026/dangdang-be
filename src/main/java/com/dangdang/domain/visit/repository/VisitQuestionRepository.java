package com.dangdang.domain.visit.repository;

import com.dangdang.domain.visit.entity.VisitQuestion;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

// 진료 질문 DB 저장·조회
public interface VisitQuestionRepository extends JpaRepository<VisitQuestion, Long> {

    // 이 일정의 살아 있는 질문 전부: 정렬 순서 → 먼저 만든 순
    // 출처 카드도 같이 가져옴 (응답의 sourceCardWithdrawn을 질문마다 카드를 또 조회해서 만들지 않게)
    @EntityGraph(attributePaths = "sourceCard")
    List<VisitQuestion> findAllByVisitIdAndDeletedAtIsNullOrderBySortOrderAscIdAsc(Long visitId);

    // 이 일정의 살아 있는 질문 수 (리포트 「물어볼 것 N개」)
    long countByVisitIdAndDeletedAtIsNull(Long visitId);

    // 중복 막기 — 같은 진료 · 같은 카드 · 같은 내용의 살아 있는 질문 (유니크 인덱스 ux_visit_questions_card_content과 같은 기준)
    @Query("""
            select q from VisitQuestion q
            where q.visit.id = :visitId
              and q.sourceCard.id = :cardId
              and q.content = :content
              and q.deletedAt is null
            """)
    Optional<VisitQuestion> findLiveByCardAndContent(@Param("visitId") Long visitId, @Param("cardId") Long cardId,
                                                     @Param("content") String content);

    // 중복 막기 — 같은 진료 · 같은 당당이 메시지 · 같은 내용의 살아 있는 질문 (ux_visit_questions_chat_content과 같은 기준)
    @Query("""
            select q from VisitQuestion q
            where q.visit.id = :visitId
              and q.chatMessage.id = :chatMessageId
              and q.content = :content
              and q.deletedAt is null
            """)
    Optional<VisitQuestion> findLiveByChatMessageAndContent(@Param("visitId") Long visitId,
                                                            @Param("chatMessageId") Long chatMessageId,
                                                            @Param("content") String content);

    // 이 당당이 메시지들 중 「진료 질문에 담긴(살아 있는 질문이 있는)」 메시지 id (대화 목록 addedToVisit)
    @Query("""
            select distinct q.chatMessage.id from VisitQuestion q
            where q.chatMessage.id in :chatMessageIds
              and q.deletedAt is null
            """)
    List<Long> findAddedChatMessageIds(@Param("chatMessageIds") Collection<Long> chatMessageIds);

    // 이 일정에 붙은 이 질문 (지운 것도 찾음 → 다시 지우기 요청에 처음 지운 시각으로 답하려고)
    // 다른 일정의 질문 id로는 못 찾음
    // 찾으면서 이 질문 줄을 잠금 (트랜잭션이 끝날 때까지). 같은 질문 삭제가 동시에 두 번 와도
    // 나중 요청은 앞 요청이 끝난 뒤 "이미 지움"을 읽어서 처음 지운 시각을 덮어쓰지 않음
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select q from VisitQuestion q where q.id = :id and q.visit.id = :visitId")
    Optional<VisitQuestion> findByIdAndVisitIdForUpdate(@Param("id") Long id, @Param("visitId") Long visitId);

    // 이 일정의 살아 있는 질문 중 가장 큰 정렬 순서. 질문이 없으면 -1 (정렬 순서를 안 보내면 맨 뒤로 넣으려고)
    @Query("""
            select coalesce(max(q.sortOrder), -1) from VisitQuestion q
            where q.visit.id = :visitId
              and q.deletedAt is null
            """)
    int findMaxSortOrder(@Param("visitId") Long visitId);

    // 일정을 지울 때 그 일정의 살아 있는 질문도 같이 지움 (soft delete)
    // 나중에 챗봇·리포트처럼 질문을 직접 읽는 기능에서 지운 일정의 질문이 섞이지 않게
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update VisitQuestion q set q.deletedAt = :now
            where q.visit.id = :visitId
              and q.deletedAt is null
            """)
    void deleteAllOfVisit(@Param("visitId") Long visitId, @Param("now") Instant now);

    // 병원을 지울 때 같이 지운 일정(그 병원 · 같은 지운 시각)의 살아 있는 질문도 지움 (soft delete)
    // 일정을 먼저 지운 뒤 부른다 → 잠금 순서가 일정 하나 지우기와 같다 (visits → visit_questions → visit_notes)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update VisitQuestion q set q.deletedAt = :now
            where q.deletedAt is null
              and q.visit.id in (
                  select v.id from Visit v
                  where v.user.id = :userId
                    and v.careSiteId = :careSiteId
                    and v.deletedAt = :now)
            """)
    void deleteAllOfVisitsDeletedWithCareSite(@Param("userId") Long userId, @Param("careSiteId") Long careSiteId,
                                              @Param("now") Instant now);
}
