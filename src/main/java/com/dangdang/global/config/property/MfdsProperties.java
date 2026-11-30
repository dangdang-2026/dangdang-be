package com.dangdang.global.config.property;

import org.springframework.boot.context.properties.ConfigurationProperties;

// 식약처 식품영양성분DB 공공데이터 API 설정
// serviceKey = 공공데이터포털 일반 인증키 (.env의 MFDS_SERVICE_KEY). 심평원 키와 다른 계정 키다
@ConfigurationProperties("mfds")
public record MfdsProperties(String serviceKey) {

    public boolean hasServiceKey() {
        return serviceKey != null && !serviceKey.isBlank();
    }
}
