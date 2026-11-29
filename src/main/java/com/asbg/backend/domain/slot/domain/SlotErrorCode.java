package com.asbg.backend.domain.slot.domain;

import com.asbg.backend.global.exception.BaseErrorCode;
import org.springframework.http.HttpStatus;

public enum SlotErrorCode implements BaseErrorCode {
    ADMISSION_TOKEN_INVALID(HttpStatus.FORBIDDEN, "SLOT_403_1", "입장 토큰이 없거나 유효하지 않습니다."),
    // 대기열 입장 토큰 구현 후 만료 검증에서 사용합니다.
    ADMISSION_TOKEN_EXPIRED(HttpStatus.GONE, "SLOT_410_1", "입장 토큰이 만료되었습니다.");

    private final HttpStatus status;
    private final String code;
    private final String message;

    SlotErrorCode(HttpStatus status, String code, String message) {
        this.status = status;
        this.code = code;
        this.message = message;
    }

    @Override
    public HttpStatus status() {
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
