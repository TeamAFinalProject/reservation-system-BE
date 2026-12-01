package com.asbg.backend.domain.reservation.dto.response;

import com.asbg.backend.domain.reservation.domain.ReservationStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

public record ReservationCancelResponse(
        @Schema(description = "예약 식별 ID", example = "152") Long reservationId,
        @Schema(description = "예약 번호", example = "20261201000152") String reservationNumber,
        @Schema(description = "예약 상태", example = "CANCELLED") ReservationStatus status,
        @Schema(description = "예약 취소 일시(시간대 표기 없음)", example = "2026-11-22T13:30:00") LocalDateTime cancelledAt
) {
}