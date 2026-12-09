package com.asbg.backend.domain.member.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

public record WithdrawalRequest(
        @NotNull @BcryptPassword
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        @Schema(accessMode = Schema.AccessMode.WRITE_ONLY, description = "UTF-8 기준 최대 72바이트",
                example = "test1234!")
        String password
) {
    @Override
    public String toString() {
        return "WithdrawalRequest";
    }
}
