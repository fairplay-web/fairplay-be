package com.fairplay.deliverable.entity;

import com.fairplay.deliverable.storage.PreparedFile;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;
import lombok.Getter;

@Getter
@Entity
@Table(name = "deliverables")
public class Deliverable {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false) private Long teamId;
    private Long taskId;
    @Column(nullable = false) private UUID authorId;
    @Column(nullable = false, length = 100) private String title;
    @Column(length = 2000) private String description;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 32)
    private DeliverableCategory category;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 16)
    private DeliverableType type;
    @Column(columnDefinition = "text") private String text;
    @Column(length = 100) private String fileKey;
    @Column(length = 255) private String originalFilename;
    @Column(length = 100) private String contentType;
    private Long sizeBytes;
    @Column(nullable = false) private Long version;
    @Column(nullable = false) private OffsetDateTime createdAt;
    @Column(nullable = false) private OffsetDateTime updatedAt;

    protected Deliverable() {}

    public Deliverable(Long teamId, Long taskId, UUID authorId, String title, String description,
                       DeliverableCategory category, DeliverableType type, String text,
                       PreparedFile preparedFile, OffsetDateTime now) {
        this.teamId = teamId; this.taskId = taskId; this.authorId = authorId;
        this.title = title; this.description = description; this.category = category;
        this.type = type; this.text = text;
        if (preparedFile != null) applyPreparedFileMetadata(preparedFile);
        this.version = 0L; this.createdAt = now; this.updatedAt = now;
    }

    public boolean revise(String title, String description, DeliverableCategory category, String text,
                          PreparedFile replacementFile, OffsetDateTime now) {
        boolean hasActualChanges = !Objects.equals(this.title, title) || !Objects.equals(this.description, description)
                || this.category != category || !Objects.equals(this.text, text)
                || replacementFile != null;
        this.title = title; this.description = description; this.category = category; this.text = text;
        if (replacementFile != null) applyPreparedFileMetadata(replacementFile);
        this.version++; this.updatedAt = now;
        return hasActualChanges;
    }

    private void applyPreparedFileMetadata(PreparedFile preparedFile) {
        fileKey = preparedFile.fileKey();
        originalFilename = preparedFile.originalFilename();
        contentType = preparedFile.contentType();
        sizeBytes = preparedFile.sizeBytes();
    }
}
