package com.fairplay.announcement.service;

import com.fairplay.announcement.entity.Announcement;
import com.fairplay.announcement.exception.AnnouncementException;
import com.fairplay.announcement.repository.AnnouncementRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional
public class AnnouncementAccess {
    private final AnnouncementRepository announcementRepository;
    private final SpaceRepository spaceRepository;
    private final MembershipAccess membershipAccess;

    void requireSpaceMember(Long spaceId, UUID userId) {
        if (!spaceRepository.existsById(spaceId)) {
            throw SpaceException.spaceNotFound();
        }
        membershipAccess.requireSpaceMember(spaceId, userId);
    }

    void requireSpaceManager(Long spaceId, UUID userId) {
        if (!spaceRepository.existsById(spaceId)) {
            throw SpaceException.spaceNotFound();
        }
        membershipAccess.requireSpaceManager(spaceId, userId);
    }

    Announcement findInSpace(Long spaceId, Long announcementId) {
        Long announcementSpaceId = announcementRepository.findSpaceIdById(announcementId)
                .orElseThrow(AnnouncementException::notFound);
        if (!announcementSpaceId.equals(spaceId)) {
            throw ApiException.forbidden();
        }
        return announcementRepository.findById(announcementId).orElseThrow(AnnouncementException::notFound);
    }

    Announcement lockInSpace(Long spaceId, Long announcementId) {
        Long announcementSpaceId = announcementRepository.findSpaceIdById(announcementId)
                .orElseThrow(AnnouncementException::notFound);
        if (!announcementSpaceId.equals(spaceId)) {
            throw ApiException.forbidden();
        }
        return announcementRepository.findByIdForUpdate(announcementId).orElseThrow(AnnouncementException::notFound);
    }

    void requireMatchingVersion(Announcement announcement, Long expectedVersion) {
        if (!Long.valueOf(announcement.getVersion()).equals(expectedVersion)) {
            throw AnnouncementException.versionConflict();
        }
    }
}
