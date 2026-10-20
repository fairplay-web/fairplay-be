package com.fairplay.taskcomment.dto.request;

import com.fairplay.common.api.ApiException;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.NotNull;

public record UpdateTaskCommentRequest(@NotNull String content) {
    @JsonAnySetter
    public void rejectUnknownField(String field, Object value) {
        throw ApiException.invalidRequest();
    }
}
