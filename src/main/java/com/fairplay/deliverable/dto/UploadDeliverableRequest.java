package com.fairplay.deliverable.dto;

import com.fairplay.deliverable.entity.DeliverableCategory;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record UploadDeliverableRequest(
        @Positive Long taskId,
        @NotBlank @Size(max = 100) String title,
        @Size(max = 2000) String description,
        @NotNull DeliverableCategory category
) {}
