package com.dangdang.domain.criteria.entity;

import com.dangdang.domain.criteria.enums.MeasureSlot;
import com.dangdang.domain.user.entity.User;
import com.dangdang.global.common.KoreanTime;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Getter
@Entity
@Table(name = "criteria_versions")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CriteriaVersion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id")
    private User user;

    private Long careSiteId;

    @JdbcTypeCode(SqlTypes.SMALLINT)         // DB 칸이 SMALLINT라서
    private Integer postMealMinutes;         // null = 아직 몰라요

    @JdbcTypeCode(SqlTypes.JSON)             // DB 칸이 JSONB라서
    private List<MeasureSlot> measureSlots;

    @JdbcTypeCode(SqlTypes.SMALLINT)
    private Integer fastingTarget;           // 공복 목표(미만), null이면 비교 안 함

    @JdbcTypeCode(SqlTypes.SMALLINT)
    private Integer postMealTarget;          // 식후 목표(미만)

    @Column(length = 255)
    private String sourceNote;               // "10/1 진료 때 들은 대로" 같은 메모

    @Column(nullable = false)
    private LocalDate effectiveFrom;         // 적용 시작일 (한국 날짜). 화면 표시·호환용

    @Column(nullable = false)
    private Instant effectiveAt;             // 적용 시작 시각. 오늘 적용이면 등록한 순간, 아니면 그날 0시(한국) (#259)

    @Column(nullable = false, updatable = false)
    private Instant createdAt;               // 저장한 순간

    @Column(nullable = false, updatable = false)
    private boolean autoEmpty;               // true = 기준 없는 날짜에 혈당을 저장해서 서버가 만든 빈 기준 (사용자가 칸을 다 비워 등록한 기준은 false)

    public static CriteriaVersion of(User user, Integer postMealMinutes, List<MeasureSlot> measureSlots,
                                     Integer fastingTarget, Integer postMealTarget, String sourceNote,
                                     LocalDate effectiveFrom, Instant now) {
        CriteriaVersion c = new CriteriaVersion();
        c.user = user;
        c.postMealMinutes = postMealMinutes;
        c.measureSlots = measureSlots;
        c.fastingTarget = fastingTarget;
        c.postMealTarget = postMealTarget;
        c.sourceNote = sourceNote;
        c.effectiveFrom = effectiveFrom;
        // 오늘부터면 등록한 순간부터 → 같은 날 바꾸기 전에 잰 기록은 앞 기준으로 판정됨
        // 분 단위로 자름: 13:00:27에 등록하고 바로 「13:00」에 잰 기록을 적어도 새 기준이 붙게 (잰 시각은 분까지만 고름)
        c.effectiveAt = effectiveFrom.equals(KoreanTime.dateOf(now))
                ? now.truncatedTo(ChronoUnit.MINUTES)
                : KoreanTime.startOfDay(effectiveFrom);
        c.createdAt = now;
        return c;
    }

    // 기준이 하나도 없는 사람용 "빈 기준" (목표·시간 다 비움). autoEmpty로 표시해서 사용자가 다 비워 등록한 기준과 구분
    public static CriteriaVersion empty(User user, LocalDate today, Instant now) {
        CriteriaVersion c = of(user, null, null, null, null, null, today, now);
        c.effectiveAt = KoreanTime.startOfDay(today);   // 빈 기준은 그날 0시부터 (그날 먼저 잰 기록도 덮게)
        c.autoEmpty = true;
        return c;
    }
}
