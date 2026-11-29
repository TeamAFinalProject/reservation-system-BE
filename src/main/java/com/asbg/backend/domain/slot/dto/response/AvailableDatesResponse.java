package com.asbg.backend.domain.slot.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.List;

public record AvailableDatesResponse(List<DateResponse> dates) {

    public record DateResponse(
            @Schema(example = "2026-12-01") LocalDate date,
            @Schema(example = "true") boolean isAvailable
    ) {
    }
}
