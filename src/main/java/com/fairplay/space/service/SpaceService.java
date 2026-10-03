package com.fairplay.space.service;

import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceJoinCode;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.entity.SpaceStatus;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceJoinCodeRepository;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class SpaceService {

    private final MembershipAccess access;
    private final SpaceRepository spaceRepository;
    private final SpaceJoinCodeRepository spaceJoinCodeRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;

    public Space createSpace(
            UUID managerId,
            String name,
            String description,
            OffsetDateTime startAt,
            OffsetDateTime endAt,
            SpaceStatus status
    ) {
        if (!startAt.isBefore(endAt)) {
            throw SpaceException.invalidPeriod();
        }
        Space space = new Space(
                managerId,
                name,
                description,
                startAt,
                endAt,
                status
        );

        Space savedSpace = spaceRepository.save(space);

        SpaceMembership membership = new SpaceMembership(
                savedSpace.getId(),
                managerId,
                SpaceMemberRole.MANAGER
        );

        spaceMembershipRepository.save(membership);

        return savedSpace;
    }

    public SpaceJoinCode createJoinCode(
            UUID managerId,
            Long spaceId,
            Long expirationMinutes
    ) {
        getExistingSpace(spaceId);
        access.requireSpaceManager(spaceId, managerId);

        if (spaceJoinCodeRepository.existsBySpaceId(spaceId)) {
            throw SpaceException.joinCodeAlreadyExists();
        }

        return saveJoinCode(spaceId, expirationMinutes);
    }

    public SpaceJoinCode rotateJoinCode(
            UUID managerId,
            Long spaceId,
            Long expirationMinutes
    ) {
        getExistingSpace(spaceId);
        access.requireSpaceManager(spaceId, managerId);

        spaceJoinCodeRepository.deleteBySpaceId(spaceId);

        return saveJoinCode(spaceId, expirationMinutes);
    }

    @Transactional(readOnly = true)
    public SpaceJoinCode getActiveJoinCode(UUID userId, Long spaceId) {
        getExistingSpace(spaceId);
        access.requireSpaceManager(spaceId, userId);

        return spaceJoinCodeRepository
                .findFirstBySpaceIdAndExpiresAtAfterOrderByCreatedAtDesc(spaceId, OffsetDateTime.now(ZoneOffset.UTC))
                .orElseThrow(SpaceException::joinCodeNotFound);
    }

    public void revokeJoinCode(UUID userId, Long spaceId) {
        getExistingSpace(spaceId);
        access.requireSpaceManager(spaceId, userId);

        spaceJoinCodeRepository.deleteBySpaceId(spaceId);
    }

    private SpaceJoinCode saveJoinCode(Long spaceId, Long expirationMinutes) {
        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(expirationMinutes);

        SpaceJoinCode joinCode = new SpaceJoinCode(
                spaceId,
                createRandomCode(),
                expiresAt
        );

        return spaceJoinCodeRepository.save(joinCode);
    }

    public void joinSpace(UUID userId, String code) {
        SpaceJoinCode joinCode = spaceJoinCodeRepository.findByCode(code)
                .orElseThrow(SpaceException::invalidJoinCode);

        if (joinCode.isExpired()) {
            throw SpaceException.joinCodeExpired();
        }

        if (spaceMembershipRepository.existsBySpaceIdAndUserId(joinCode.getSpaceId(), userId)) {
            throw SpaceException.alreadySpaceMember();
        }

        SpaceMembership membership = new SpaceMembership(
                joinCode.getSpaceId(),
                userId,
                SpaceMemberRole.USER
        );

        spaceMembershipRepository.save(membership);
    }

    @Transactional(readOnly = true)
    public List<SpaceMembership> getMySpaceMemberships(UUID userId) {
        return spaceMembershipRepository.findByUserId(userId);
    }

    private Space getExistingSpace(Long spaceId) {
        return spaceRepository.findById(spaceId)
                .orElseThrow(SpaceException::spaceNotFound);
    }

    private String createRandomCode() {
        return UUID.randomUUID()
                .toString()
                .replace("-", "")
                .substring(0, 8)
                .toUpperCase();
    }
}
