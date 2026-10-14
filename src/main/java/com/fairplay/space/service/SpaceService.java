package com.fairplay.space.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.exception.EvaluationException;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.space.dto.response.MySpaceSummaryResponse;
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
    private static final int JOIN_CODE_LENGTH = 8;

    private final MembershipAccess membershipAccess;
    private final SpaceRepository spaceRepository;
    private final SpaceJoinCodeRepository spaceJoinCodeRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final ActivityLogService activityLogService;
    private final EvaluationRoundRepository evaluationRoundRepository;
    private final Clock clock;

    public Space createSpace(UUID managerId, String name, String description, OffsetDateTime startAt,
                             OffsetDateTime endAt) {
        if (!startAt.isBefore(endAt)) throw SpaceException.invalidPeriod();
        OffsetDateTime now = OffsetDateTime.now(clock);
        Space space = spaceRepository.save(new Space(
                managerId, name, description, startAt, endAt, now));
        spaceMembershipRepository.save(new SpaceMembership(space.getId(), managerId, SpaceMemberRole.MANAGER, now));
        return space;
    }

    @Transactional(readOnly = true)
    public SpaceResponse getSpace(UUID userId, Long spaceId) {
        Space space = getExistingSpace(spaceId);
        SpaceMembership membership = spaceMembershipRepository.findBySpaceIdAndUserId(spaceId, userId)
                .orElseThrow(ApiException::forbidden);
        return SpaceResponse.from(space, membership.getRole(), OffsetDateTime.now(clock));
    }

    @Transactional(readOnly = true)
    public List<MySpaceSummaryResponse> getMySpaces(UUID userId) {
        List<SpaceMembership> memberships = spaceMembershipRepository.findByUserIdOrderByJoinedAtDescSpaceIdDesc(userId);
        Map<Long, Space> spacesById = findSpacesByMemberships(memberships);
        OffsetDateTime now = OffsetDateTime.now(clock);
        return memberships.stream()
                .map(membership -> MySpaceSummaryResponse.from(spacesById.get(membership.getSpaceId()), membership, now))
                .toList();
    }

    public SpaceResponse updateTeamBuildingPeriod(UUID userId, Long spaceId, OffsetDateTime opensAt,
                                                  OffsetDateTime closesAt, Long expectedVersion) {
        Space space = lockSpace(spaceId);
        membershipAccess.requireSpaceManager(spaceId, userId);
        space.requireTeamBuildingPeriodEditable(expectedVersion);
        OffsetDateTime now = OffsetDateTime.now(clock);
        validateTeamBuildingPeriod(opensAt, closesAt, now);
        evaluationRoundRepository.findBySpaceIdAndTypeAndStatus(spaceId, EvaluationRoundType.MID,
                EvaluationRoundStatus.DRAFT).ifPresent(mid -> {
            if (closesAt.isAfter(mid.getOpensAt())) throw EvaluationException.scheduleConflict();
        });
        Map<String, Object> beforePeriod = teamBuildingPeriodSnapshot(space);
        Space updatedSpace = updateTeamBuildingPeriodAndReload(spaceId, opensAt, closesAt, now, expectedVersion);
        activityLogService.record(userId, "TEAM_BUILDING_PERIOD_UPDATED", "SPACE", spaceId,
                beforePeriod, teamBuildingPeriodSnapshot(updatedSpace), now);
        return SpaceResponse.from(updatedSpace, SpaceMemberRole.MANAGER, now);
    }

    public SpaceJoinCode createJoinCode(UUID managerId, Long spaceId, Long expirationMinutes) {
        lockSpace(spaceId);
        membershipAccess.requireSpaceManager(spaceId, managerId);
        String previousCode = spaceJoinCodeRepository.findBySpaceId(spaceId).map(SpaceJoinCode::getCode).orElse(null);
        spaceJoinCodeRepository.deleteBySpaceId(spaceId);
        return issueUniqueJoinCode(spaceId, expirationMinutes, previousCode);
    }

    @Transactional(readOnly = true)
    public SpaceJoinCode getActiveJoinCode(UUID userId, Long spaceId) {
        getExistingSpace(spaceId);
        membershipAccess.requireSpaceManager(spaceId, userId);
        OffsetDateTime now = OffsetDateTime.now(clock);
        return spaceJoinCodeRepository.findBySpaceId(spaceId)
                .filter(joinCode -> joinCode.isActiveAt(now)).orElseThrow(SpaceException::joinCodeNotFound);
    }

    public void revokeJoinCode(UUID userId, Long spaceId) {
        lockSpace(spaceId);
        membershipAccess.requireSpaceManager(spaceId, userId);
        spaceJoinCodeRepository.deleteBySpaceId(spaceId);
    }

    public SpaceResponse joinSpace(UUID userId, String code) {
        Long spaceId = spaceJoinCodeRepository.findSpaceIdByCode(code).orElseThrow(SpaceException::invalidJoinCode);
        Space space = lockSpace(spaceId);
        // Reload after rotation/revocation's lock; do not cache the code entity before locking.
        SpaceJoinCode joinCode = spaceJoinCodeRepository.findByCode(code).orElseThrow(SpaceException::invalidJoinCode);
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (!joinCode.isActiveAt(now)) throw SpaceException.joinCodeExpired();
        if (spaceMembershipRepository.existsBySpaceIdAndUserId(spaceId, userId)) throw SpaceException.alreadySpaceMember();
        spaceMembershipRepository.save(new SpaceMembership(spaceId, userId, SpaceMemberRole.USER, now));
        return SpaceResponse.from(space, SpaceMemberRole.USER, now);
    }

    private SpaceJoinCode issueUniqueJoinCode(Long spaceId, Long expirationMinutes, String previousCode) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        while (true) {
            String generatedCode = generateJoinCode();
            if (generatedCode.equals(previousCode)) continue;
            if (spaceJoinCodeRepository.insertIfCodeAvailable(spaceId, generatedCode, now, now.plusMinutes(expirationMinutes)) == 1) {
                return spaceJoinCodeRepository.findByCode(generatedCode).orElseThrow();
            }
        }
    }

    private String generateJoinCode() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, JOIN_CODE_LENGTH).toUpperCase();
    }

    private Map<Long, Space> findSpacesByMemberships(List<SpaceMembership> memberships) {
        List<Long> spaceIds = memberships.stream().map(SpaceMembership::getSpaceId).toList();
        return spaceRepository.findAllById(spaceIds).stream()
                .collect(Collectors.toMap(Space::getId, Function.identity()));
    }

    private Space getExistingSpace(Long spaceId) {
        return spaceRepository.findById(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private Space lockSpace(Long spaceId) {
        return spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private void validateTeamBuildingPeriod(OffsetDateTime opensAt, OffsetDateTime closesAt, OffsetDateTime now) {
        if ((opensAt == null) != (closesAt == null)
                || (opensAt != null && !opensAt.isBefore(closesAt))) throw SpaceException.invalidPeriod();
        if (!closesAt.isAfter(now)) throw SpaceException.invalidPeriod();
    }

    private Space updateTeamBuildingPeriodAndReload(Long spaceId, OffsetDateTime opensAt, OffsetDateTime closesAt,
                                                    OffsetDateTime now, Long expectedVersion) {
        if (spaceRepository.updateTeamBuildingPeriod(spaceId, opensAt, closesAt, now, expectedVersion) != 1) {
            throw SpaceException.versionConflict();
        }
        return getExistingSpace(spaceId);
    }

    private Map<String, Object> teamBuildingPeriodSnapshot(Space space) {
        Map<String, Object> snapshot = new HashMap<>();
        snapshot.put("teamBuildingOpensAt", space.getTeamBuildingOpensAt());
        snapshot.put("teamBuildingClosesAt", space.getTeamBuildingClosesAt());
        snapshot.put("version", space.getVersion());
        return snapshot;
    }
}
