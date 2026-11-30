package com.dangdang.domain.visit.repository;

import com.dangdang.domain.visit.entity.Visit;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

// 진료 일정 DB 저장·조회
public interface VisitRepository extends JpaRepository<Visit, Long> {

    // 하나 찾기: 이 id + 내 것 + 삭제 안 된 것만 (아니면 Optional.empty)
    Optional<Visit> findByIdAndUserIdAndDeletedAtIsNull(Long id, Long userId);

    // 일정 수정 — 내 일정(삭제 안 된 것) 줄을 FOR UPDATE로 잠그고 읽는다
    // 병원 지우기·일정 지우기가 먼저 잡았으면 끝날 때까지 기다렸다가, 지워졌으면 빈 값 (지운 일정을 되살리지 않게)
    // 잠금 순서는 care_sites → visits (병원 줄은 부르는 쪽이 먼저 잡는다)
    // 진료 알림이 「처리함」을 적는 중이면 끝날 때까지 기다린 뒤 최신 값(보낸 시각 포함)을 읽음
    // → 날짜를 바꿀 때 보낸 시각을 확실히 비우고, 옛 날짜 알림은 조건부 UPDATE에서 걸러짐
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from Visit v where v.id = :id and v.user.id = :userId and v.deletedAt is null")
    Optional<Visit> findMineForUpdate(@Param("id") Long id, @Param("userId") Long userId);

    // 질문·메모 추가 — 일정 줄을 FOR SHARE로 잠그고 읽는다
    // 지우기(일정 → 질문 → 메모 순서)가 먼저 잡았으면 끝난 뒤 빈 값, 추가가 먼저면 지우기가 기다렸다가 새 질문·메모까지 지운다
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select v from Visit v where v.id = :id and v.user.id = :userId and v.deletedAt is null")
    Optional<Visit> findMineForShare(@Param("id") Long id, @Param("userId") Long userId);

    // 전날 알림 차례: 진료 시각이 from 이상 to 미만(= 내일 하루) · 살아 있음 · 아직 처리 안 함 (회원도 같이 읽음)
    @Query("""
            select v from Visit v join fetch v.user
            where v.deletedAt is null
              and v.visitAt >= :from and v.visitAt < :to
              and v.dayBeforeSentAt is null
            order by v.visitAt asc, v.id asc
            """)
    List<Visit> findDayBeforeDue(@Param("from") Instant from, @Param("to") Instant to);

    // 당일 알림 차례: 진료 시각이 now 이후 to 미만(= 오늘 남은 시간) · 살아 있음 · 아직 처리 안 함
    // 이미 지난 진료(지난 시각으로 적은 일정 포함)는 「오늘 진료가 있어요」를 안 보냄
    @Query("""
            select v from Visit v join fetch v.user
            where v.deletedAt is null
              and v.visitAt > :now and v.visitAt < :to
              and v.sameDaySentAt is null
            order by v.visitAt asc, v.id asc
            """)
    List<Visit> findSameDayDue(@Param("now") Instant now, @Param("to") Instant to);

    // 진료 날짜가 바뀌면 보낸 알림 기록을 비움 → 새 날짜로 전날·당일 알림을 다시 보냄
    // 바뀐 일정 값은 아직 메모리에 있어서 지우지 않게 clearAutomatically는 끔 (@DynamicUpdate라 보낸 시각 칸은 다시 안 덮음)
    @Modifying
    @Query("update Visit v set v.dayBeforeSentAt = null, v.sameDaySentAt = null where v.id = :id")
    int clearReminderSent(@Param("id") Long id);

    // 전날 알림을 「처리함」으로 적음. 읽은 뒤에 날짜가 바뀌었거나 지워졌거나 이미 처리했으면 0 → 보내지 않음
    @Modifying(clearAutomatically = true)
    @Query("""
            update Visit v set v.dayBeforeSentAt = :now
            where v.id = :id and v.visitAt = :visitAt and v.deletedAt is null and v.dayBeforeSentAt is null
            """)
    int claimDayBefore(@Param("id") Long id, @Param("visitAt") Instant visitAt, @Param("now") Instant now);

    // 당일 알림을 「처리함」으로 적음 (조건은 전날과 같음)
    @Modifying(clearAutomatically = true)
    @Query("""
            update Visit v set v.sameDaySentAt = :now
            where v.id = :id and v.visitAt = :visitAt and v.deletedAt is null and v.sameDaySentAt is null
            """)
    int claimSameDay(@Param("id") Long id, @Param("visitAt") Instant visitAt, @Param("now") Instant now);

    // 목록 한 페이지: 진료 날짜 이른 순, 날짜 미정(null)은 맨 뒤, 같으면 먼저 만든 순
    // Slice라서 전체 개수(count)는 안 셈 → 다음 페이지가 있는지만 앎
    @Query("""
            select v from Visit v
            where v.user.id = :userId
              and v.deletedAt is null
            order by v.visitAt asc nulls last, v.id asc
            """)
    Slice<Visit> findPage(@Param("userId") Long userId, Pageable pageable);

    // 기간 안 진료 시각만 (기록 달력에서 진료일 표시용). from 이상 to 미만, 날짜 미정은 빠짐
    @Query("""
            select v.visitAt from Visit v
            where v.user.id = :userId
              and v.deletedAt is null
              and v.visitAt >= :from
              and v.visitAt < :to
            """)
    List<Instant> findVisitAtsInRange(@Param("userId") Long userId, @Param("from") Instant from,
                                      @Param("to") Instant to);

    // 이 시각보다 앞선 진료 중 가장 늦은 진료 시각 (진료용 리포트 기간 시작). 없으면 null
    @Query("""
            select max(v.visitAt) from Visit v
            where v.user.id = :userId
              and v.deletedAt is null
              and v.visitAt < :before
            """)
    Instant findLastVisitAtBefore(@Param("userId") Long userId, @Param("before") Instant before);

    // 내 진료 시각 전부 (날짜 미정·지운 일정 빼고). 지난 리포트 목록에서 진료용 기간을 한 번에 계산하려고
    @Query("""
            select v.visitAt from Visit v
            where v.user.id = :userId
              and v.deletedAt is null
              and v.visitAt is not null
            """)
    List<Instant> findAllVisitAts(@Param("userId") Long userId);

    // 병원 목록 nextVisitAt — 병원별 「다가오는 진료 중 가장 빠른 시각」을 한 번에 (N+1 안 나게)
    // 내 것 · 살아 있음 · 병원 연결됨 · 날짜 있음 · now 이후(지난 일정 제외). 다가오는 일정이 없는 병원은 줄이 아예 없음(=null로 봄)
    @Query("""
            select v.careSiteId as careSiteId, min(v.visitAt) as nextVisitAt
            from Visit v
            where v.user.id = :userId
              and v.deletedAt is null
              and v.careSiteId is not null
              and v.visitAt is not null
              and v.visitAt >= :now
            group by v.careSiteId
            """)
    List<CareSiteNextVisit> findNextVisitAtsByUser(@Param("userId") Long userId, @Param("now") Instant now);

    // 병원 하나의 nextVisitAt (병원 수정 응답용). 다가오는 일정이 없으면 null
    @Query("""
            select min(v.visitAt) from Visit v
            where v.user.id = :userId
              and v.careSiteId = :careSiteId
              and v.deletedAt is null
              and v.visitAt is not null
              and v.visitAt >= :now
            """)
    Instant findNextVisitAt(@Param("userId") Long userId, @Param("careSiteId") Long careSiteId,
                            @Param("now") Instant now);

    // C-20 병원 지우기 — 그 병원의 아직 안 온 일정(visit_at >= now)과 날짜 미정 일정을 지운다 (soft delete)
    // 지난 일정은 메모·리포트 때문에 남긴다. 조건을 UPDATE 안에 두어서, 그사이 다른 병원·지난 날짜로 바뀐 일정은 안 지운다
    // 지운 줄 수를 돌려준다
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update Visit v set v.deletedAt = :now
            where v.user.id = :userId
              and v.careSiteId = :careSiteId
              and v.deletedAt is null
              and (v.visitAt is null or v.visitAt >= :now)
            """)
    int deleteUpcomingAtCareSite(@Param("userId") Long userId, @Param("careSiteId") Long careSiteId,
                                 @Param("now") Instant now);
}
