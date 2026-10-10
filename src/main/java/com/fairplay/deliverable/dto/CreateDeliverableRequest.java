package com.fairplay.deliverable.dto;

import com.fairplay.deliverable.entity.DeliverableCategory;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record CreateDeliverableRequest(
        @Positive Long taskId,
        @NotBlank @Size(max = 100) String title,
        @Size(max = 2000) String description,
        @NotNull DeliverableCategory category,
        @NotBlank String text
) {
    @JsonAnySetter
    public void rejectUnknown(String name, Object value) {
        throw DeliverableException.invalidRequest();
    }
}
