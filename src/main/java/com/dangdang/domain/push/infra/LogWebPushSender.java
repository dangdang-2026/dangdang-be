package com.dangdang.domain.push.infra;

import com.dangdang.domain.push.entity.PushSubscription;
import com.dangdang.domain.push.enums.PushSendResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

//로컬 테스트용
@Slf4j
@Component
@ConditionalOnProperty(name = "push.sender", havingValue = "log", matchIfMissing = true)
public class LogWebPushSender implements WebPushSender {

    // 부하 테스트에서만 건당 지연을 줘 운영(webpush)의 FCM·Apple 대기를 흉내 낸다 (be #218). 평소엔 0이라 바로 보냄
    @Value("${push.log.delay-ms:0}")
    private long delayMs;

    @Override
    public PushSendResult send(PushSubscription subscription, PushMessage message) {
        if (delayMs > 0) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return PushSendResult.FAILED;
            }
        }
        log.info("[푸시] 구독 {} → {} / {}", subscription.getId(), message.title(), message.body());
        return PushSendResult.SENT;
    }
}
