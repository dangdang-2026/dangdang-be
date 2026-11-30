package com.dangdang.support;

import com.dangdang.domain.push.entity.PushSubscription;
import com.dangdang.domain.push.enums.PushSendResult;
import com.dangdang.domain.push.infra.PushMessage;
import com.dangdang.domain.push.infra.WebPushSender;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 진짜 푸시 서버 대신: 보낸 내용을 적어 두고, 주소별로 정해 둔 대답을 돌려준다
public class FakeWebPushSender implements WebPushSender {

    // 발송을 병렬로 돌리는 테스트(be #218)에서 여러 스레드가 함께 add 하므로 동기화 리스트
    public final List<PushMessage> sent = Collections.synchronizedList(new ArrayList<>());
    public final Map<String, PushSendResult> answers = new HashMap<>();
    public final Set<String> explodes = new HashSet<>();
    public Runnable onSend;   // 보낼 때마다 할 일 (테스트에서 "한 건에 몇 초 걸린다"처럼 시계 옮기기). 없으면 안 함

    @Override
    public PushSendResult send(PushSubscription subscription, PushMessage message) {
        if (explodes.contains(subscription.getEndpoint())) {
            throw new IllegalStateException("일부러 터뜨림");
        }
        sent.add(message);
        if (onSend != null) {
            onSend.run();
        }
        return answers.getOrDefault(subscription.getEndpoint(), PushSendResult.SENT);
    }

    public void clear() {
        sent.clear();
        answers.clear();
        explodes.clear();
        onSend = null;
    }
}
