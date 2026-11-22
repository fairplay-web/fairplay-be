package com.fairplay.announcement.service;

import com.fairplay.activity.service.ActivityLogService;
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
    private static final int MAX_ATTACHMENTS_PER_ANNOUNCEMENT = 10;

    private final AnnouncementAccess announcementAccess;
    private final AnnouncementResponseLoader announcementResponseLoader;
    private final AnnouncementAttachmentRepository announcementAttachmentRepository;
    private final FilePreparationService filePreparationService;
    private final FileCleanupService fileCleanupService;
    private final LocalFileStore localFileStore;
    private final ActivityLogService activityLogService;
    private final PlatformTransactionManager platformTransactionManager;
    private final Clock clock;

    public AnnouncementResponse upload(UUID userId, Long spaceId, Long announcementId, Long expectedVersion,
            MultipartFile file) {
        if (expectedVersion == null || expectedVersion < 0) {
            throw ApiException.invalidRequest();
        }
        announcementAccess.requireSpaceManager(spaceId, userId);
        announcementAccess.requireMatchingVersion(announcementAccess.findInSpace(spaceId, announcementId), expectedVersion);
        PreparedFile preparedFile = prepareAttachmentFile(file);
        try {
            return new TransactionTemplate(platformTransactionManager).execute(transaction -> {
                Announcement announcement = announcementAccess.lockInSpace(spaceId, announcementId);
                announcementAccess.requireSpaceManager(spaceId, userId);
                announcementAccess.requireMatchingVersion(announcement, expectedVersion);
                if (announcementAttachmentRepository.countByAnnouncementId(announcementId) >= MAX_ATTACHMENTS_PER_ANNOUNCEMENT) {
                    throw AnnouncementException.attachmentLimitExceeded();
                }
                fileCleanupService.claimPreparedFile(preparedFile.fileKey());
                LocalDateTime now = LocalDateTime.now(clock);
                AnnouncementAttachment attachment = announcementAttachmentRepository.saveAndFlush(
                        new AnnouncementAttachment(announcementId, preparedFile, now));
                announcement.attachmentsChanged(now);
                recordAttachmentChange(userId, "ANNOUNCEMENT_ATTACHMENT_CREATED", announcement, attachment.getId(), now);
                return announcementResponseLoader.load(announcement);
            });
        } catch (RuntimeException exception) {
            fileCleanupService.schedulePreparedFileCleanupNow(preparedFile.fileKey());
            throw exception;
        }
    }

    @Transactional
    public void delete(UUID userId, Long spaceId, Long announcementId, Long attachmentId, Long expectedVersion) {
        announcementAccess.requireSpaceManager(spaceId, userId);
        Announcement announcement = announcementAccess.lockInSpace(spaceId, announcementId);
        announcementAccess.requireSpaceManager(spaceId, userId);
        announcementAccess.requireMatchingVersion(announcement, expectedVersion);
        AnnouncementAttachment attachment = findInAnnouncement(announcementId, attachmentId);
        announcementAttachmentRepository.delete(attachment);
        announcementAttachmentRepository.flush();
        LocalDateTime now = LocalDateTime.now(clock);
        announcement.attachmentsChanged(now);
        recordAttachmentChange(userId, "ANNOUNCEMENT_ATTACHMENT_DELETED", announcement, attachmentId, now);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Download download(UUID userId, Long spaceId, Long announcementId, Long attachmentId) {
        announcementAccess.requireSpaceMember(spaceId, userId);
        announcementAccess.findInSpace(spaceId, announcementId);
        AnnouncementAttachment attachment = findInAnnouncement(announcementId, attachmentId);
        try {
            return new Download(localFileStore.open(attachment.getFileKey()), attachment.getOriginalFilename(),
                    attachment.getContentType(), attachment.getSizeBytes());
        } catch (DeliverableException exception) {
            if (exception.getCode().equals("DELIVERABLE_FILE_NOT_FOUND")) {
                throw AnnouncementException.attachmentFileNotFound();
            }
            throw exception;
        }
    }

    private AnnouncementAttachment findInAnnouncement(Long announcementId, Long attachmentId) {
        AnnouncementAttachment attachment = announcementAttachmentRepository.findById(attachmentId)
                .orElseThrow(AnnouncementException::attachmentNotFound);
        if (!attachment.getAnnouncementId().equals(announcementId)) {
            throw ApiException.forbidden();
        }
        return attachment;
    }

    private PreparedFile prepareAttachmentFile(MultipartFile file) {
        try {
            return filePreparationService.prepare(file);
        } catch (DeliverableException exception) {
            if (exception.getCode().equals("INVALID_DELIVERABLE_FILE")) {
                throw AnnouncementException.invalidAttachment();
            }
            throw exception;
        }
    }

    private void recordAttachmentChange(UUID userId, String action, Announcement announcement, Long attachmentId, LocalDateTime now) {
        activityLogService.record(userId, action, "ANNOUNCEMENT", announcement.getId(), Map.of(),
                Map.of("fields", List.of("attachments"), "version", announcement.getVersion(), "attachmentId", attachmentId), now);
    }

    public record Download(InputStream stream, String filename, String contentType, long sizeBytes) { }
}
