package com.asbg.backend.domain.queue.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

public record QueueStatusResponse(
        @Schema(description = "내 앞의 대기 사용자 수", example = "15") long aheadCount,
        @Schema(description = "예약 화면 입장 가능 여부", example = "false") boolean canEnter,
        @Schema(description = "입장 토큰 (입장 가능할 때만)", nullable = true) String admissionToken,
        @Schema(description = "입장 토큰 만료 시각 (UTC)", nullable = true, example = "2026-11-30T05:05:00Z") Instant admissionExpiresAt
) {
    public static QueueStatusResponse waiting(long aheadCount) {
        return new QueueStatusResponse(aheadCount, false, null, null);
    }

    public static QueueStatusResponse admitted(String token, Instant expiresAt) {
        return new QueueStatusResponse(0, true, token, expiresAt);
    }
}
