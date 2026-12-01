package com.asbg.backend.domain.reservation.dto.response;

import com.asbg.backend.domain.reservation.domain.ReservationStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;

public record ReservationConfirmResponse(
        @Schema(example = "152") Long reservationId,
        @Schema(example = "20261201000152") String reservationNumber,
        @Schema(example = "CONFIRMED") ReservationStatus status,
        @Schema(example = "2026-12-01T10:00:00") LocalDateTime startAt,
        @Schema(example = "2026-12-01T11:00:00") LocalDateTime endAt
) {
}