package com.dangdang.domain.chat.exception;

import com.dangdang.global.exception.model.BaseErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ChatErrorCode implements BaseErrorCode {
    CANNOT_RATE("CHAT_40001", "당당이 답에만 평가할 수 있어요.", HttpStatus.BAD_REQUEST),
    MESSAGE_NOT_FOUND("CHAT_40401", "대화를 찾을 수 없어요.", HttpStatus.NOT_FOUND),
    // 같은 질문 번호(clientRequestId)의 앞 요청이 아직 답을 만드는 중 (#174). 잠시 뒤 같은 번호로 다시 보내거나 목록을 다시 불러옴
    STILL_ANSWERING("CHAT_40901", "앞서 보낸 질문의 답을 아직 만들고 있어요. 잠시 뒤 다시 확인해 주세요.", HttpStatus.CONFLICT);

    private final String code;
    private final String message;
    private final HttpStatus status;
}
