package com.fairplay.announcement.service;

import com.fairplay.assistant.AssistantEvents;
import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.announcement.dto.request.CreateAnnouncementRequest;
import com.fairplay.announcement.dto.request.UpdateAnnouncementRequest;
import com.fairplay.announcement.dto.response.AnnouncementResponse;
import com.fairplay.announcement.dto.response.AnnouncementPageResponse;
import com.fairplay.announcement.entity.Announcement;
import com.fairplay.announcement.exception.AnnouncementException;
import com.fairplay.announcement.repository.AnnouncementRepository;
import com.fairplay.announcement.repository.AnnouncementAttachmentRepository;
import com.fairplay.announcement.dto.response.AnnouncementAttachmentResponse;
import com.fairplay.announcement.entity.AnnouncementAttachment;
import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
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
    private final AnnouncementAttachmentRepository attachmentRepository;
    private final SpaceRepository spaceRepository;
    private final UserRepository userRepository;
    private final MembershipAccess membershipAccess;
    private final ActivityLogService activityLogs;
    private final AssistantEvents assistantEvents;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AnnouncementPageResponse list(UUID userId, Long spaceId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw ApiException.invalidRequest();
        requireSpaceMember(spaceId, userId);
        long totalCount = announcementRepository.countBySpaceId(spaceId);
        return new AnnouncementPageResponse(responses(announcementRepository.findPage(spaceId, size, (long) page * size)), totalCount);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AnnouncementResponse get(UUID userId, Long spaceId, Long announcementId) {
        requireSpaceMember(spaceId, userId);
        Announcement announcement = findInSpace(spaceId, announcementId);
        return response(announcement);
    }

    public AnnouncementResponse create(UUID userId, Long spaceId, CreateAnnouncementRequest request) {
        requireSpaceManager(spaceId, userId);
        LocalDateTime now = LocalDateTime.now(clock);
        Announcement announcement = announcementRepository.saveAndFlush(new Announcement(spaceId, userId, request, now));
        activityLogs.record(userId, "ANNOUNCEMENT_CREATED", "ANNOUNCEMENT", announcement.getId(), Map.of(),
                auditSnapshot(announcement), now);
        assistantEvents.announcement(userId, spaceId, announcement.getId(), announcement.getTitle(), "CREATED", now);
        return response(announcement);
    }

    public AnnouncementResponse update(UUID userId, Long spaceId, Long announcementId, UpdateAnnouncementRequest request) {
        requireSpaceManager(spaceId, userId);
        Announcement announcement = lockInSpace(spaceId, announcementId);
        requireSpaceManager(spaceId, userId);
        requireVersion(announcement, request.expectedVersion());
        Map<String, Object> before = auditSnapshot(announcement);
        LocalDateTime now = LocalDateTime.now(clock);
        boolean changed = !announcement.getTitle().equals(request.title().strip())
                || !announcement.getContent().equals(request.content().strip()) || announcement.isPinned() != request.pinned();
        announcement.revise(request, now);
        announcementRepository.flush();
        activityLogs.record(userId, "ANNOUNCEMENT_UPDATED", "ANNOUNCEMENT", announcement.getId(), before,
                auditSnapshot(announcement), now);
        if (changed) assistantEvents.announcement(userId, spaceId, announcement.getId(), announcement.getTitle(), "UPDATED", now);
        return response(announcement);
    }

    public void delete(UUID userId, Long spaceId, Long announcementId, Long expectedVersion) {
        requireSpaceManager(spaceId, userId);
        Announcement announcement = lockInSpace(spaceId, announcementId);
        requireSpaceManager(spaceId, userId);
        requireVersion(announcement, expectedVersion);
        LocalDateTime now = LocalDateTime.now(clock);
        activityLogs.record(userId, "ANNOUNCEMENT_DELETED", "ANNOUNCEMENT", announcement.getId(),
                auditSnapshot(announcement), Map.of(), now);
        announcementRepository.delete(announcement);
        announcementRepository.flush();
    }

    void requireSpaceMember(Long spaceId, UUID userId) {
        if (!spaceRepository.existsById(spaceId)) throw SpaceException.spaceNotFound();
        membershipAccess.requireSpaceMember(spaceId, userId);
    }

    void requireSpaceManager(Long spaceId, UUID userId) {
        if (!spaceRepository.existsById(spaceId)) throw SpaceException.spaceNotFound();
        membershipAccess.requireSpaceManager(spaceId, userId);
    }

    Announcement findInSpace(Long spaceId, Long announcementId) {
        Long announcementSpaceId = announcementRepository.findSpaceIdById(announcementId)
                .orElseThrow(AnnouncementException::notFound);
        if (!announcementSpaceId.equals(spaceId)) throw ApiException.forbidden();
        return announcementRepository.findById(announcementId).orElseThrow(AnnouncementException::notFound);
    }

    Announcement lockInSpace(Long spaceId, Long announcementId) {
        Long announcementSpaceId = announcementRepository.findSpaceIdById(announcementId)
                .orElseThrow(AnnouncementException::notFound);
        if (!announcementSpaceId.equals(spaceId)) throw ApiException.forbidden();
        return announcementRepository.findByIdForUpdate(announcementId).orElseThrow(AnnouncementException::notFound);
    }

    void requireVersion(Announcement announcement, Long expectedVersion) {
        if (!Long.valueOf(announcement.getVersion()).equals(expectedVersion)) throw AnnouncementException.versionConflict();
    }

    private List<AnnouncementResponse> responses(List<Announcement> announcements) {
        if (announcements.isEmpty()) return List.of();
        Map<UUID, String> authorNames = userRepository.findAllById(announcements.stream()
                        .map(Announcement::getAuthorId).distinct().toList()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
        Map<Long, List<AnnouncementAttachmentResponse>> attachments = attachmentRepository
                .findByAnnouncementIdInOrderByIdAsc(announcements.stream().map(Announcement::getId).toList()).stream()
                .collect(Collectors.groupingBy(AnnouncementAttachment::getAnnouncementId,
                        Collectors.mapping(AnnouncementAttachmentResponse::from, Collectors.toList())));
        return announcements.stream().map(announcement -> AnnouncementResponse.from(announcement,
                authorNames.get(announcement.getAuthorId()), attachments.getOrDefault(announcement.getId(), List.of()))).toList();
    }

    AnnouncementResponse response(Announcement announcement) {
        String authorName = userRepository.findById(announcement.getAuthorId()).map(User::getName)
                .orElseThrow(ApiException::forbidden);
        return AnnouncementResponse.from(announcement, authorName, attachmentRepository
                .findByAnnouncementIdOrderByIdAsc(announcement.getId()).stream()
                .map(AnnouncementAttachmentResponse::from).toList());
    }

    private Map<String, Object> auditSnapshot(Announcement announcement) {
        return Map.of("fields", MUTABLE_FIELDS, "version", announcement.getVersion());
    }
}
