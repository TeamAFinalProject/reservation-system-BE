package com.asbg.backend.domain.reservation.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record ReservationConfirmRequest(
        @NotNull
        @Schema(description = "예약할 시간대 식별 ID", example = "1")
        Long slotId
) {
}