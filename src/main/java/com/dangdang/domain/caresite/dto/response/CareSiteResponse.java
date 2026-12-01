package com.dangdang.domain.caresite.dto.response;

import com.dangdang.domain.caresite.entity.CareSite;
import com.dangdang.domain.caresite.enums.Department;

import java.time.Instant;

// 병원 하나 응답
public record CareSiteResponse(
        Long careSiteId,
        String name,
        Department department,
        String hiraCode,
        String address,
        String phone,
        String roleNote,
        boolean primary,
        int sortOrder,
        Instant nextVisitAt,       // 이 병원의 다가오는 진료 중 가장 빠른 시각 (읽기 전용, visits에서 계산). 없으면 null
        Instant createdAt,
        Instant updatedAt) {

    // 엔티티 -> 응답 (다음 진료 없음). 새로 등록한 병원은 아직 일정이 없어서 null
    public static CareSiteResponse from(CareSite c) {
        return from(c, null);
    }

    // 엔티티 + 다음 진료 시각 -> 응답
    public static CareSiteResponse from(CareSite c, Instant nextVisitAt) {
        return new CareSiteResponse(
                c.getId(), c.getName(), c.getDepartment(), c.getHiraCode(), c.getAddress(), c.getPhone(),
                c.getRoleNote(), c.isPrimary(), c.getSortOrder(), nextVisitAt, c.getCreatedAt(), c.getUpdatedAt());
    }
}
