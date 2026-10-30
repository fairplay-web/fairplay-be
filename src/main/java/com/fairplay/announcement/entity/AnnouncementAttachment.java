package com.fairplay.announcement.entity;

import com.fairplay.deliverable.storage.PreparedFile;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.Getter;

@Getter
@Entity
@Table(name = "announcement_attachments")
public class AnnouncementAttachment {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(name = "announcement_id", nullable = false)
    private Long announcementId;
    @Column(name = "file_key", nullable = false, length = 100)
    private String fileKey;
    @Column(name = "original_filename", nullable = false)
    private String originalFilename;
    @Column(name = "content_type", nullable = false, length = 150)
    private String contentType;
    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    protected AnnouncementAttachment() { }

    public AnnouncementAttachment(Long announcementId, PreparedFile file, LocalDateTime now) {
        this.announcementId = announcementId;
        this.fileKey = file.fileKey();
        this.originalFilename = file.originalFilename();
        this.contentType = file.contentType();
        this.sizeBytes = file.sizeBytes();
        this.createdAt = now;
    }
}
