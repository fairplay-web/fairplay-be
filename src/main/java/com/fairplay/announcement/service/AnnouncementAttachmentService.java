package com.fairplay.announcement.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.assistant.AssistantEvents;
import com.fairplay.announcement.dto.response.AnnouncementResponse;
import com.fairplay.announcement.entity.Announcement;
import com.fairplay.announcement.entity.AnnouncementAttachment;
import com.fairplay.announcement.exception.AnnouncementException;
import com.fairplay.announcement.repository.AnnouncementAttachmentRepository;
import com.fairplay.common.api.ApiException;
import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.storage.FileCleanupService;
import com.fairplay.deliverable.storage.FilePreparationService;
import com.fairplay.deliverable.storage.LocalFileStore;
import com.fairplay.deliverable.storage.PreparedFile;
import java.io.InputStream;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class AnnouncementAttachmentService {
    private final AnnouncementService announcements;
    private final AnnouncementAttachmentRepository attachments;
    private final FilePreparationService filePreparation;
    private final FileCleanupService fileCleanup;
    private final LocalFileStore fileStore;
    private final ActivityLogService activityLogs;
    private final AssistantEvents assistantEvents;
    private final PlatformTransactionManager transactions;
    private final Clock clock;

    public AnnouncementResponse upload(UUID userId, Long spaceId, Long announcementId, Long expectedVersion,
            MultipartFile file) {
        if (expectedVersion == null || expectedVersion < 0) throw ApiException.invalidRequest();
        announcements.requireSpaceManager(spaceId, userId);
        announcements.requireVersion(announcements.findInSpace(spaceId, announcementId), expectedVersion);
        PreparedFile prepared = prepare(file);
        try {
            return new TransactionTemplate(transactions).execute(transaction -> {
                Announcement announcement = announcements.lockInSpace(spaceId, announcementId);
                announcements.requireSpaceManager(spaceId, userId);
                announcements.requireVersion(announcement, expectedVersion);
                if (attachments.countByAnnouncementId(announcementId) >= 10) {
                    throw AnnouncementException.attachmentLimitExceeded();
                }
                fileCleanup.claimPreparedFile(prepared.fileKey());
                LocalDateTime now = LocalDateTime.now(clock);
                AnnouncementAttachment attachment = attachments.saveAndFlush(new AnnouncementAttachment(announcementId, prepared, now));
                announcement.attachmentsChanged(now);
                record(userId, "ANNOUNCEMENT_ATTACHMENT_CREATED", announcement, attachment.getId(), now);
                return announcements.response(announcement);
            });
        } catch (RuntimeException exception) {
            fileCleanup.schedulePreparedFileCleanupNow(prepared.fileKey());
            throw exception;
        }
    }

    @Transactional
    public void delete(UUID userId, Long spaceId, Long announcementId, Long attachmentId, Long expectedVersion) {
        announcements.requireSpaceManager(spaceId, userId);
        Announcement announcement = announcements.lockInSpace(spaceId, announcementId);
        announcements.requireSpaceManager(spaceId, userId);
        announcements.requireVersion(announcement, expectedVersion);
        AnnouncementAttachment attachment = findInAnnouncement(announcementId, attachmentId);
        attachments.delete(attachment);
        attachments.flush();
        LocalDateTime now = LocalDateTime.now(clock);
        announcement.attachmentsChanged(now);
        record(userId, "ANNOUNCEMENT_ATTACHMENT_DELETED", announcement, attachmentId, now);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Download download(UUID userId, Long spaceId, Long announcementId, Long attachmentId) {
        announcements.requireSpaceMember(spaceId, userId);
        announcements.findInSpace(spaceId, announcementId);
        AnnouncementAttachment attachment = findInAnnouncement(announcementId, attachmentId);
        try {
            return new Download(fileStore.open(attachment.getFileKey()), attachment.getOriginalFilename(),
                    attachment.getContentType(), attachment.getSizeBytes());
        } catch (DeliverableException exception) {
            if (exception.getCode().equals("DELIVERABLE_FILE_NOT_FOUND")) throw AnnouncementException.attachmentFileNotFound();
            throw exception;
        }
    }

    private AnnouncementAttachment findInAnnouncement(Long announcementId, Long attachmentId) {
        AnnouncementAttachment attachment = attachments.findById(attachmentId).orElseThrow(AnnouncementException::attachmentNotFound);
        if (!attachment.getAnnouncementId().equals(announcementId)) throw ApiException.forbidden();
        return attachment;
    }

    private PreparedFile prepare(MultipartFile file) {
        try { return filePreparation.prepare(file); }
        catch (DeliverableException exception) {
            if (exception.getCode().equals("INVALID_DELIVERABLE_FILE")) throw AnnouncementException.invalidAttachment();
            throw exception;
        }
    }

    private void record(UUID userId, String action, Announcement announcement, Long attachmentId, LocalDateTime now) {
        activityLogs.record(userId, action, "ANNOUNCEMENT", announcement.getId(), Map.of(),
                Map.of("fields", List.of("attachments"), "version", announcement.getVersion(), "attachmentId", attachmentId), now);
        assistantEvents.announcement(userId, announcement.getSpaceId(), announcement.getId(), announcement.getTitle(), "UPDATED", now);
    }

    public record Download(InputStream stream, String filename, String contentType, long sizeBytes) { }
}
