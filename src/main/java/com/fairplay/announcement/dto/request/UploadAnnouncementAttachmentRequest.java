package com.fairplay.announcement.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public record UploadAnnouncementAttachmentRequest(@NotNull @PositiveOrZero Long expectedVersion) {
}
