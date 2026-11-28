package com.asbg.backend.domain.slot.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

public record SlotsResponse(List<SlotResponse> slots) {

    public record SlotResponse(
            @Schema(example = "1") Long slotId,
            @Schema(example = "2026-12-01T10:00:00") LocalDateTime startAt,
            @Schema(example = "2026-12-01T11:00:00") LocalDateTime endAt,
            @Schema(example = "true") boolean isAvailable
    ) {
    }
}
