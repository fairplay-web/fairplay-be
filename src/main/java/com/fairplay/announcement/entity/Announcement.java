package com.fairplay.announcement.entity;

import com.fairplay.announcement.dto.request.CreateAnnouncementRequest;
import com.fairplay.announcement.dto.request.UpdateAnnouncementRequest;
import com.fairplay.common.api.ApiException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(name = "space_announcements")
public class Announcement {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "space_id", nullable = false)
    private Long spaceId;

    @Column(name = "author_id", nullable = false)
    private UUID authorId;

    @Column(nullable = false, length = 100)
    private String title;

    @Column(nullable = false, length = 5000)
    private String content;

    @Column(nullable = false)
    private boolean pinned;

    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    protected Announcement() {
    }

    public Announcement(Long spaceId, UUID authorId, CreateAnnouncementRequest request, LocalDateTime now) {
        this.spaceId = spaceId;
        this.authorId = authorId;
        this.createdAt = now;
        this.version = 0;
        apply(request.getTitle(), request.getContent(), request.pinnedOrFalse(), now);
    }

    public void revise(UpdateAnnouncementRequest request, LocalDateTime now) {
        apply(request.title(), request.content(), request.pinned(), now);
        version++;
    }

    public void attachmentsChanged(LocalDateTime now) {
        version++;
        updatedAt = now;
    }

    private void apply(String proposedTitle, String proposedContent, boolean proposedPinned, LocalDateTime now) {
        title = normalize(proposedTitle, 100);
        content = normalize(proposedContent, 5000);
        pinned = proposedPinned;
        updatedAt = now;
    }

    private String normalize(String value, int maxLength) {
        if (value == null) throw ApiException.invalidRequest();
        String normalized = value.strip();
        if (normalized.isEmpty() || normalized.length() > maxLength) throw ApiException.invalidRequest();
        return normalized;
    }
}
