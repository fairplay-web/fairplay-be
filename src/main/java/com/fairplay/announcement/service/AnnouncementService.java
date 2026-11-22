package com.fairplay.announcement.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.announcement.dto.request.CreateAnnouncementRequest;
import com.fairplay.announcement.dto.request.UpdateAnnouncementRequest;
import com.fairplay.announcement.dto.response.AnnouncementResponse;
import com.fairplay.announcement.dto.response.AnnouncementPageResponse;
import com.fairplay.announcement.entity.Announcement;
import com.fairplay.announcement.repository.AnnouncementRepository;
import com.fairplay.common.api.ApiException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

@Service
@RequiredArgsConstructor
@Transactional
public class AnnouncementService {
    private static final List<String> MUTABLE_FIELDS = List.of("title", "content", "pinned");

    private final AnnouncementRepository announcementRepository;
    private final AnnouncementAccess announcementAccess;
    private final AnnouncementResponseLoader announcementResponseLoader;
    private final ActivityLogService activityLogService;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AnnouncementPageResponse list(UUID userId, Long spaceId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw ApiException.invalidRequest();
        }
        announcementAccess.requireSpaceMember(spaceId, userId);
        long totalCount = announcementRepository.countBySpaceId(spaceId);
        List<Announcement> announcements = announcementRepository.findPage(spaceId, size, (long) page * size);
        return new AnnouncementPageResponse(announcementResponseLoader.loadAll(announcements), totalCount);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AnnouncementResponse get(UUID userId, Long spaceId, Long announcementId) {
        announcementAccess.requireSpaceMember(spaceId, userId);
        Announcement announcement = announcementAccess.findInSpace(spaceId, announcementId);
        return announcementResponseLoader.load(announcement);
    }

    public AnnouncementResponse create(UUID userId, Long spaceId, CreateAnnouncementRequest request) {
        announcementAccess.requireSpaceManager(spaceId, userId);
        LocalDateTime now = LocalDateTime.now(clock);
        Announcement announcement = announcementRepository.saveAndFlush(new Announcement(spaceId, userId, request, now));
        activityLogService.record(userId, "ANNOUNCEMENT_CREATED", "ANNOUNCEMENT", announcement.getId(), Map.of(),
                auditSnapshot(announcement), now);
        return announcementResponseLoader.load(announcement);
    }

    public AnnouncementResponse update(UUID userId, Long spaceId, Long announcementId, UpdateAnnouncementRequest request) {
        announcementAccess.requireSpaceManager(spaceId, userId);
        Announcement announcement = announcementAccess.lockInSpace(spaceId, announcementId);
        announcementAccess.requireSpaceManager(spaceId, userId);
        announcementAccess.requireMatchingVersion(announcement, request.expectedVersion());
        Map<String, Object> before = auditSnapshot(announcement);
        LocalDateTime now = LocalDateTime.now(clock);
        announcement.revise(request, now);
        announcementRepository.flush();
        activityLogService.record(userId, "ANNOUNCEMENT_UPDATED", "ANNOUNCEMENT", announcement.getId(), before,
                auditSnapshot(announcement), now);
        return announcementResponseLoader.load(announcement);
    }

    public void delete(UUID userId, Long spaceId, Long announcementId, Long expectedVersion) {
        announcementAccess.requireSpaceManager(spaceId, userId);
        Announcement announcement = announcementAccess.lockInSpace(spaceId, announcementId);
        announcementAccess.requireSpaceManager(spaceId, userId);
        announcementAccess.requireMatchingVersion(announcement, expectedVersion);
        LocalDateTime now = LocalDateTime.now(clock);
        activityLogService.record(userId, "ANNOUNCEMENT_DELETED", "ANNOUNCEMENT", announcement.getId(),
                auditSnapshot(announcement), Map.of(), now);
        announcementRepository.delete(announcement);
        announcementRepository.flush();
    }

    private Map<String, Object> auditSnapshot(Announcement announcement) {
        return Map.of("fields", MUTABLE_FIELDS, "version", announcement.getVersion());
    }
}
