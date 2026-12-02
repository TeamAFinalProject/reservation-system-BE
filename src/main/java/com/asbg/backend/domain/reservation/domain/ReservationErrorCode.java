package com.asbg.backend.domain.reservation.domain;

import com.asbg.backend.global.exception.BaseErrorCode;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

// 이미 예약이 있는 경우는 대기열 진입과 같은 QueueErrorCode.ALREADY_RESERVED(QUEUE_409_2)를 씁니다.
@AllArgsConstructor
public enum ReservationErrorCode implements BaseErrorCode {
    SLOT_NOT_FOUND(HttpStatus.NOT_FOUND, "RESERVATION_404_1", "존재하지 않는 예약 시간대입니다."),
    SLOT_CLOSED(HttpStatus.CONFLICT, "RESERVATION_409_1", "해당 시간대의 예약이 마감되었습니다."),

    RESERVATION_NOT_FOUND(HttpStatus.NOT_FOUND, "RESERVATION_404_2", "존재하지 않는 예약입니다."),
    NOT_RESERVATION_OWNER(HttpStatus.FORBIDDEN, "RESERVATION_403_1", "본인의 예약이 아닙니다."),
    ALREADY_CANCELLED(HttpStatus.CONFLICT, "RESERVATION_409_2", "이미 취소된 예약입니다."),
    // 취소 가능 시점 정책은 팀 검토 중입니다. (이슈 #41) 정해지는 대로 상태 코드와 메시지를 조정합니다.
    CANCEL_NOT_ALLOWED(HttpStatus.CONFLICT, "RESERVATION_409_3", "이용이 시작된 예약은 취소할 수 없습니다."),
    ;

    private final HttpStatus status;
    private final String code;
    private final String message;

    @Override
    public HttpStatusCode status() {
        return status;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }
}