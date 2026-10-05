package com.fairplay.approval.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fairplay.common.api.ApiException;
import jakarta.validation.constraints.NotBlank;

public record RejectCompletionRequest(@NotBlank String reason) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw ApiException.invalidRequest();
    }
}
