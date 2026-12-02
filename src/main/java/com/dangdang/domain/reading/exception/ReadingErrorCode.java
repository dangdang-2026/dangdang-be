package com.dangdang.domain.reading.exception;

import com.dangdang.global.exception.model.BaseErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum ReadingErrorCode implements BaseErrorCode {
    // 목록 조회 입력 오류
    INVALID_DATE_RANGE("READING_40001", "시작 날짜가 끝 날짜보다 늦어요.", HttpStatus.BAD_REQUEST),
    INVALID_CURSOR("READING_40002", "cursorAt과 cursorId는 같이 보내 주세요.", HttpStatus.BAD_REQUEST),
    // 수정 입력 오류
    NOTHING_TO_UPDATE("READING_40003", "바꿀 값을 하나 이상 보내 주세요.", HttpStatus.BAD_REQUEST),
    // 등록·수정 입력 오류
    VALUE_OR_METER_LIMIT("READING_40004", "혈당 숫자나 HI·LO 중 하나만 보내 주세요.", HttpStatus.BAD_REQUEST),
    MEASURED_BEFORE_MEAL("READING_40005", "식후 혈당은 식사 시작 뒤 시각으로 적어 주세요.", HttpStatus.BAD_REQUEST),
    // 되돌리기 (D-08)
    NOT_DELETED("READING_40901", "지우지 않은 기록이에요.", HttpStatus.CONFLICT),
    UNDO_EXPIRED("READING_40902", "지운 지 5분이 지나서 되돌릴 수 없어요.", HttpStatus.CONFLICT),
    MEAL_DELETED("READING_40904", "이 혈당의 식사 기록이 지워졌어요. 식사를 먼저 되돌려 주세요.", HttpStatus.CONFLICT),
    // 지운 뒤 같은 등록 번호(client_request_id)로 다시 등록해 둔 기록이 있어, 되살리면 살아 있는 줄이 둘이 됨 (uq_readings_client_request 충돌)
    RESTORE_DUPLICATE_KEY("READING_40905", "같은 등록 번호로 새로 저장한 기록이 있어 되돌릴 수 없어요.", HttpStatus.CONFLICT),

    // 같은 기록을 다른 곳(다른 기기 등)에서 먼저 고치거나 지움
    VERSION_CONFLICT("READING_40903", "다른 곳에서 먼저 고쳤어요. 새로고침한 뒤 다시 시도해 주세요.", HttpStatus.CONFLICT),

    // 없음·삭제됨·남의 기록 모두 같은 404 (남의 기록이 "있다"는 것도 알려주지 않으려고)
    READING_NOT_FOUND("READING_40401", "혈당 기록을 찾을 수 없어요.", HttpStatus.NOT_FOUND);

    private final String code;
    private final String message;
    private final HttpStatus status;
}
