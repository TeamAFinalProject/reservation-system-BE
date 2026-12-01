package com.asbg.backend.domain.reservation.dto.response;

import com.asbg.backend.domain.reservation.domain.ReservationStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

public record MyReservationsResponse(List<ReservationResponse> reservations) {

    public record ReservationResponse(
            @Schema(example = "1") Long reservationId,
            @Schema(example = "20261201000152") String reservationNumber,
            @Schema(example = "CONFIRMED") ReservationStatus status,
            @Schema(example = "2026-12-01T10:00:00") LocalDateTime startAt,
            @Schema(example = "2026-12-01T11:00:00") LocalDateTime endAt,
            @Schema(nullable = true, example = "2026-11-21T15:30:00",
                    description = "취소 일시(시간대 표기 없음). 취소하지 않은 예약은 null") LocalDateTime cancelledAt
    ) {
    }
}
