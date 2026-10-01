package com.fairplay.space.service;

import com.fairplay.space.entity.Space;
import com.fairplay.space.entity.SpaceJoinCode;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.entity.SpaceMembership;
import com.fairplay.space.entity.SpaceStatus;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceJoinCodeRepository;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.space.repository.SpaceRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class SpaceService {

    private final SpaceRepository spaceRepository;
    private final SpaceJoinCodeRepository spaceJoinCodeRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;

    public Space createSpace(
            UUID managerId,
            String name,
            String description,
            LocalDateTime startAt,
            LocalDateTime endAt,
            SpaceStatus status
    ) {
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
        Space space = getSpace(spaceId);
        validateManager(space, managerId);

        if (spaceJoinCodeRepository.existsBySpaceId(spaceId)) {
            throw new IllegalArgumentException("이미 발급된 참여 코드가 있습니다.");
        }

        return saveJoinCode(spaceId, expirationMinutes);
    }

    public SpaceJoinCode rotateJoinCode(
            UUID managerId,
            Long spaceId,
            Long expirationMinutes
    ) {
        Space space = getSpace(spaceId);
        validateManager(space, managerId);

        spaceJoinCodeRepository.deleteBySpaceId(spaceId);

        return saveJoinCode(spaceId, expirationMinutes);
    }

    @Transactional(readOnly = true)
    public SpaceJoinCode getActiveJoinCode(UUID userId, Long spaceId) {
        getExistingSpace(spaceId);
        validateManagerMembership(spaceId, userId);

        return spaceJoinCodeRepository
                .findFirstBySpaceIdAndExpiresAtAfterOrderByCreatedAtDesc(spaceId, LocalDateTime.now())
                .orElseThrow(SpaceException::joinCodeNotFound);
    }

    public void revokeJoinCode(UUID userId, Long spaceId) {
        getExistingSpace(spaceId);
        validateManagerMembership(spaceId, userId);

        spaceJoinCodeRepository.deleteBySpaceId(spaceId);
    }

    private SpaceJoinCode saveJoinCode(Long spaceId, Long expirationMinutes) {
        LocalDateTime expiresAt = LocalDateTime.now().plusMinutes(expirationMinutes);

        SpaceJoinCode joinCode = new SpaceJoinCode(
                spaceId,
                createRandomCode(),
                expiresAt
        );

        return spaceJoinCodeRepository.save(joinCode);
    }

    public void joinSpace(UUID userId, String code) {
        SpaceJoinCode joinCode = spaceJoinCodeRepository.findByCode(code)
                .orElseThrow(() -> new IllegalArgumentException("유효하지 않은 참여 코드입니다."));

        if (joinCode.isExpired()) {
            throw new IllegalArgumentException("만료된 참여 코드입니다.");
        }

        if (spaceMembershipRepository.existsBySpaceIdAndUserId(joinCode.getSpaceId(), userId)) {
            throw new IllegalArgumentException("이미 가입한 스페이스입니다.");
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

    private Space getSpace(Long spaceId) {
        return spaceRepository.findById(spaceId)
                .orElseThrow(() -> new IllegalArgumentException("스페이스를 찾을 수 없습니다."));
    }

    private Space getExistingSpace(Long spaceId) {
        return spaceRepository.findById(spaceId)
                .orElseThrow(SpaceException::spaceNotFound);
    }

    private void validateManagerMembership(Long spaceId, UUID userId) {
        if (!spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(
                spaceId, userId, SpaceMemberRole.MANAGER)) {
            throw SpaceException.forbidden();
        }
    }

    private void validateManager(Space space, UUID managerId) {
        if (!space.getManagerId().equals(managerId)) {
            throw new IllegalArgumentException("스페이스 관리자만 참여 코드를 발급할 수 있습니다.");
        }
    }

    private String createRandomCode() {
        return UUID.randomUUID()
                .toString()
                .replace("-", "")
                .substring(0, 8)
                .toUpperCase();
    }
}
