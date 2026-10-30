package com.fairplay.announcement.dto.response;

import com.fairplay.announcement.entity.AnnouncementAttachment;
import java.time.LocalDateTime;

public record AnnouncementAttachmentResponse(Long id, String originalFilename, String contentType,
        long sizeBytes, LocalDateTime createdAt) {
    public static AnnouncementAttachmentResponse from(AnnouncementAttachment attachment) {
        return new AnnouncementAttachmentResponse(attachment.getId(), attachment.getOriginalFilename(),
                attachment.getContentType(), attachment.getSizeBytes(), attachment.getCreatedAt());
    }
}
