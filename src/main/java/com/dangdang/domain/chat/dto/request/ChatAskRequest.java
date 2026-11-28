package com.dangdang.domain.chat.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ChatAskRequest(
        @Schema(description = "물어볼 말 (500자까지)", example = "지난주 공복 혈당 보여 줘")
        @NotBlank(message = "물어볼 말을 적어 주세요.")
        @Size(max = 500, message = "500자까지 적을 수 있어요.")
        String content,

        // 앱이 질문마다 새로 정한 번호 (선택, #174). 대기 시간이 지나 같은 질문을 다시 보낼 땐 같은 번호로
        @Schema(description = "질문 번호 (선택, 영문·숫자·-·_ 64자까지, UUID 권장). 같은 번호로 다시 보내면 AI를 다시 부르지 않고 남긴 답을 돌려줌",
                example = "8f1c2e0a-5b7d-4f3e-9a21-6c4d2b9e7f10")
        @Pattern(regexp = "^[A-Za-z0-9_-]{1,64}$", message = "질문 번호는 영문·숫자·-·_ 64자까지예요.")
        String clientRequestId) {
}
