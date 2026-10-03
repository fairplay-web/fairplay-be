package com.fairplay.space.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.space.dto.response.MySpaceSummaryResponse;
import com.fairplay.space.dto.response.SpaceDetailResponse;
import com.fairplay.space.dto.response.SpaceResponse;
import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceJoinCode;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceJoinCodeRepository;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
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
    private final ActivityLogService activityLogs;
    private final Clock clock;

    public Space createSpace(UUID managerId, String name, String description, OffsetDateTime startAt,
                             OffsetDateTime endAt, OffsetDateTime opensAt, OffsetDateTime closesAt) {
        if (!startAt.isBefore(endAt)) throw SpaceException.invalidPeriod();
        validateTeamBuildingPeriod(opensAt, closesAt);
        OffsetDateTime now = OffsetDateTime.now(clock);
        Space space = spaceRepository.save(new Space(
                managerId, name, description, startAt, endAt, opensAt, closesAt, now));
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), managerId, SpaceMemberRole.MANAGER, now));
        return space;
    }

    public SpaceResponse toResponse(Space space) {
        return SpaceResponse.from(space, OffsetDateTime.now(clock));
    }

    @Transactional(readOnly = true)
    public SpaceDetailResponse getSpace(UUID userId, Long spaceId) {
        Space space = getExistingSpace(spaceId);
        SpaceMembership membership = spaceMembershipRepository.findBySpaceIdAndUserId(spaceId, userId)
                .orElseThrow(ApiException::forbidden);
        return SpaceDetailResponse.from(space, membership.getRole(), OffsetDateTime.now(clock));
    }

    @Transactional(readOnly = true)
    public List<MySpaceSummaryResponse> getMySpaces(UUID userId) {
        List<SpaceMembership> memberships = spaceMembershipRepository.findByUserIdOrderByJoinedAtDescSpaceIdDesc(userId);
        Map<Long, Space> spaces = spaceRepository.findAllById(memberships.stream()
                        .map(SpaceMembership::getSpaceId).toList()).stream()
                .collect(Collectors.toMap(Space::getId, Function.identity()));
        OffsetDateTime now = OffsetDateTime.now(clock);
        return memberships.stream().map(m -> MySpaceSummaryResponse.from(spaces.get(m.getSpaceId()), m, now)).toList();
    }

    public SpaceResponse updateTeamBuildingPeriod(UUID userId, Long spaceId, OffsetDateTime opensAt,
                                                  OffsetDateTime closesAt, Long expectedVersion) {
        Space space = lockSpace(spaceId);
        access.requireSpaceManager(spaceId, userId);
        if (!space.getVersion().equals(expectedVersion)) throw SpaceException.versionConflict();
        if (space.getMembershipLockedAt() != null) throw SpaceException.membershipLocked();
        OffsetDateTime now = OffsetDateTime.now(clock);
        validateTeamBuildingPeriod(opensAt, closesAt);
        if (!closesAt.isAfter(now)) throw SpaceException.invalidPeriod();
        Map<String, Object> before = periodSnapshot(space);
        if (spaceRepository.updateTeamBuildingPeriod(spaceId, opensAt, closesAt, now, expectedVersion) != 1) {
            throw SpaceException.versionConflict();
        }
        space = getExistingSpace(spaceId);
        activityLogs.record(userId, "TEAM_BUILDING_PERIOD_UPDATED", "SPACE", spaceId,
                before, periodSnapshot(space), now);
        return SpaceResponse.from(space, now);
    }

    public SpaceJoinCode createJoinCode(UUID managerId, Long spaceId, Long expirationMinutes) {
        lockSpace(spaceId);
        access.requireSpaceManager(spaceId, managerId);
        if (spaceJoinCodeRepository.existsBySpaceId(spaceId)) throw SpaceException.joinCodeAlreadyExists();
        return saveJoinCode(spaceId, expirationMinutes, null);
    }

    public SpaceJoinCode rotateJoinCode(UUID managerId, Long spaceId, Long expirationMinutes) {
        lockSpace(spaceId);
        access.requireSpaceManager(spaceId, managerId);
        String previous = spaceJoinCodeRepository.findBySpaceId(spaceId).map(SpaceJoinCode::getCode).orElse(null);
        spaceJoinCodeRepository.deleteBySpaceId(spaceId);
        return saveJoinCode(spaceId, expirationMinutes, previous);
    }

    @Transactional(readOnly = true)
    public SpaceJoinCode getActiveJoinCode(UUID userId, Long spaceId) {
        getExistingSpace(spaceId);
        access.requireSpaceManager(spaceId, userId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        return spaceJoinCodeRepository.findBySpaceId(spaceId)
                .filter(code -> now.isBefore(code.getExpiresAt())).orElseThrow(SpaceException::joinCodeNotFound);
    }

    public void revokeJoinCode(UUID userId, Long spaceId) {
        lockSpace(spaceId);
        access.requireSpaceManager(spaceId, userId);
        spaceJoinCodeRepository.deleteBySpaceId(spaceId);
    }

    public SpaceMembership joinSpace(UUID userId, String code) {
        Long spaceId = spaceJoinCodeRepository.findSpaceIdByCode(code).orElseThrow(SpaceException::invalidJoinCode);
        lockSpace(spaceId);
        // Reload after rotation/revocation's lock; do not cache the code entity before locking.
        SpaceJoinCode joinCode = spaceJoinCodeRepository.findByCode(code).orElseThrow(SpaceException::invalidJoinCode);
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!now.isBefore(joinCode.getExpiresAt())) throw SpaceException.joinCodeExpired();
        if (spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, userId)) throw SpaceException.alreadySpaceMember();
        return spaceMembershipRepository.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER, now));
    }

    private SpaceJoinCode saveJoinCode(Long spaceId, Long expirationMinutes, String previous) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        while (true) {
            String code = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
            if (code.equals(previous)) continue;
            if (spaceJoinCodeRepository.insertIfCodeAvailable(spaceId, code, now, now.plusMinutes(expirationMinutes)) == 1) {
                return spaceJoinCodeRepository.findByCode(code).orElseThrow();
            }
        }
    }

    private Space getExistingSpace(Long spaceId) {
        return spaceRepository.findById(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private Space lockSpace(Long spaceId) {
        return spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private void validateTeamBuildingPeriod(OffsetDateTime opensAt, OffsetDateTime closesAt) {
        if ((opensAt == null) != (closesAt == null)
                || (opensAt != null && !opensAt.isBefore(closesAt))) throw SpaceException.invalidPeriod();
    }

    private Map<String, Object> periodSnapshot(Space space) {
        Map<String, Object> snapshot = new HashMap<>();
        snapshot.put("teamBuildingOpensAt", space.getTeamBuildingOpensAt());
        snapshot.put("teamBuildingClosesAt", space.getTeamBuildingClosesAt());
        snapshot.put("version", space.getVersion());
        return snapshot;
    }
}
