package com.asbg.backend.domain.queue.domain;

import com.asbg.backend.global.exception.BaseErrorCode;
import lombok.AllArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

@AllArgsConstructor
public enum QueueErrorCode implements BaseErrorCode {
    NOT_ADMITTED(HttpStatus.FORBIDDEN, "QUEUE_403_1", "입장 허가를 받지 않았습니다."),
    TOKEN_EXPIRED(HttpStatus.FORBIDDEN, "QUEUE_403_2", "입장 토큰이 만료되었습니다. 다시 대기열에 진입해 주세요."),
    ALREADY_RESERVED(HttpStatus.CONFLICT, "QUEUE_409_2", "이미 예약이 완료되었습니다."),
    ANOTHER_TAB_ACTIVE(HttpStatus.CONFLICT, "QUEUE_409_3", "다른 탭에서 대기 중입니다."),
    NOT_IN_QUEUE(HttpStatus.NOT_FOUND, "QUEUE_404_1", "대기열에 등록되어 있지 않습니다."),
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
