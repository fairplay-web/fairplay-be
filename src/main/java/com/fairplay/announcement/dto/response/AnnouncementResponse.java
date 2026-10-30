package com.fairplay.announcement.dto.response;

import com.fairplay.announcement.entity.Announcement;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.List;

public record AnnouncementResponse(
        Long id,
        Long spaceId,
        UUID authorId,
        String authorName,
        String title,
        String content,
        boolean pinned,
        long version,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<AnnouncementAttachmentResponse> attachments
) {
    public static AnnouncementResponse from(Announcement announcement, String authorName,
            List<AnnouncementAttachmentResponse> attachments) {
        return new AnnouncementResponse(announcement.getId(), announcement.getSpaceId(), announcement.getAuthorId(),
                authorName, announcement.getTitle(), announcement.getContent(), announcement.isPinned(),
                announcement.getVersion(), announcement.getCreatedAt(), announcement.getUpdatedAt(), attachments);
    }
}
