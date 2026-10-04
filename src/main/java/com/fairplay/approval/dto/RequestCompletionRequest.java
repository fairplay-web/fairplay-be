package com.fairplay.approval.dto;

import com.fairplay.common.api.ApiException;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record RequestCompletionRequest(@NotNull @PositiveOrZero Long expectedVersion) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw ApiException.invalidRequest();
    }
}
