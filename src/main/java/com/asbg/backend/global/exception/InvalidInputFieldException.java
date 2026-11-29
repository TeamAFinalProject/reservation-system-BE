package com.asbg.backend.global.exception;

public class InvalidInputFieldException extends RuntimeException {
    private final String field;

    public InvalidInputFieldException(String field) {
        super(ErrorCode.INVALID_INPUT_VALUE.message());
        this.field = field;
    }

    public String field() {
        return field;
    }
}
