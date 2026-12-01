package com.dangdang.domain.pregnancy.service;

import com.dangdang.domain.pregnancy.enums.PregnancyState;
import com.dangdang.domain.pregnancy.repository.PregnancyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// 측정 알림을 보내도 되는 상태인지 (PP-01, E-04). 공복·자기 전 알림 만들기와 모든 측정 알림 보내기가 같이 쓴다
@Component
@RequiredArgsConstructor
public class MeasurementPause {

    private final PregnancyRepository pregnancyRepository;

    // 임신 중·산후면 보낸다 (산후 관리 모드에선 마이페이지로 측정 알림을 다시 켤 수 있다, #228). 입원·다른 상황(PAUSED)이면 멈춘다
    // 실제 발송은 측정 알림 설정(measurementEnabled)과 함께 봐서, 산후엔 설정이 켜져 있을 때만 간다. 임신 정보를 아직 안 적은 사람은 보낸다
    @Transactional(readOnly = true)
    public boolean allowsMeasurement(Long userId) {
        return pregnancyRepository.findByUserIdAndStateNot(userId, PregnancyState.ENDED)
                .map(p -> p.getState() == PregnancyState.PREGNANT || p.getState() == PregnancyState.POSTPARTUM)
                .orElseGet(() -> !pregnancyRepository.existsByUserIdAndState(userId, PregnancyState.ENDED));
    }
}
