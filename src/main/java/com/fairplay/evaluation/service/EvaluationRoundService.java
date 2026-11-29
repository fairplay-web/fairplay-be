package com.fairplay.evaluation.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.UpdateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse.SubmissionStatus;
import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundParticipant;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.exception.EvaluationException;
import com.fairplay.evaluation.repository.EvaluationRoundParticipantRepository;
import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.space.entity.Space;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.repository.TeamRepository;
import com.fairplay.team.service.TeamLifecycleGuard;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class EvaluationRoundService {
    private final EvaluationRoundRepository evaluationRoundRepository;
    private final EvaluationRoundParticipantRepository evaluationRoundParticipantRepository;
    private final SpaceRepository spaceRepository;
    private final TeamRepository teamRepository;
    private final TeamLifecycleGuard teamLifecycleGuard;
    private final MembershipAccess membershipAccess;
    private final ActivityLogService activityLogService;
    private final Clock clock;
    private final EvaluationRoundLifecycleService evaluationRoundLifecycleService;

    public EvaluationRoundResponse create(UUID userId, Long spaceId, CreateEvaluationRoundRequest request) {
        Space space = lockSpace(spaceId);
        membershipAccess.requireSpaceManager(spaceId, userId);
        if (request.type() == EvaluationRoundType.FINAL) {
            // 새 마감 일정이 커밋되기 전에도 업무 쓰기가 마감 검사를 우회하지 않도록 한다.
            acquireExclusiveTeamLocksInSpace(spaceId);
        }
        LocalDateTime now = now();
        validateNewWindow(request.type(), request.opensAt(), request.closesAt(), now);
        validateSchedule(space, request.type(), request.opensAt(), request.closesAt());
        if (evaluationRoundRepository.findBySpaceIdAndType(spaceId, request.type()).isPresent()) {
            throw EvaluationException.roundConflict();
        }
        EvaluationRound round = evaluationRoundRepository.save(new EvaluationRound(
                spaceId, request.type(), request.opensAt(), request.closesAt()));
        activityLogService.record(userId, "EVALUATION_ROUND_CREATED", "EVALUATION_ROUND", round.getId(), Map.of(),
                Map.of("type", request.type().name(), "status", round.getStatus().name()), now);
        return loadRoundResponse(round, userId, now);
    }

    @Transactional(readOnly = true)
    public List<EvaluationRoundResponse> list(UUID userId, Long spaceId) {
        membershipAccess.requireSpaceMember(spaceId, userId);
        LocalDateTime asOf = now();
        return evaluationRoundRepository.findBySpaceIdOrderByOpensAtAscIdAsc(spaceId).stream()
                .map(round -> loadRoundResponse(round, userId, asOf)).toList();
    }

    public EvaluationRoundResponse update(UUID userId, Long roundId, UpdateEvaluationRoundRequest request) {
        EvaluationRound round = lockRound(roundId);
        Space space = lockSpace(round.getSpaceId());
        membershipAccess.requireSpaceManager(space.getId(), userId);
        LocalDateTime now = now();
        if (!round.getVersion().equals(request.expectedVersion())) {
            throw SpaceException.versionConflict();
        }
        if (requiresTeamLocksForFinalStartChange(round, request, now)) {
            // 작업 쓰기와 시작 시각 변경이 같은 팀에서 동시에 확정되지 않도록 한다.
            acquireExclusiveTeamLocksInSpace(space.getId());
            now = now();
        }
        switch (round.getStatus()) {
            case DRAFT -> updateDraftSchedule(round, space, request, now);
            case OPEN -> updateOpenSchedule(round, space, request, now);
            case CLOSED -> throw EvaluationException.invalidRoundState();
        }
        activityLogService.record(userId, "EVALUATION_ROUND_UPDATED", "EVALUATION_ROUND", round.getId(), Map.of(),
                Map.of("status", round.getStatus().name()), now);
        evaluationRoundRepository.flush();
        return loadRoundResponse(round, userId, now);
    }

    private void updateDraftSchedule(EvaluationRound round, Space space,
                                     UpdateEvaluationRoundRequest request, LocalDateTime now) {
        if (hasReachedFinalWorkCutoff(round, now)) {
            if (request.opensAt() != null) {
                throw ApiException.invalidRequest();
            }
            validateWindow(round.getOpensAt(), request.closesAt(), now);
            round.reviseDraftClosingTime(request.closesAt());
            return;
        }
        if (request.opensAt() == null) {
            throw ApiException.invalidRequest();
        }
        validateNewWindow(round.getType(), request.opensAt(), request.closesAt(), now);
        validateSchedule(space, round.getType(), request.opensAt(), request.closesAt());
        round.reviseDraftWindow(request.opensAt(), request.closesAt());
    }

    private void updateOpenSchedule(EvaluationRound round, Space space,
                                    UpdateEvaluationRoundRequest request, LocalDateTime now) {
        if (request.opensAt() != null || !request.closesAt().isAfter(now)) {
            throw ApiException.invalidRequest();
        }
        round.reviseOpenClosingTime(request.closesAt(), now);
        if (!round.getOpensAt().isBefore(request.closesAt())) {
            throw EvaluationException.invalidWindow();
        }
        validateSchedule(space, round.getType(), round.getOpensAt(), request.closesAt());
    }

    private void validateSchedule(Space space, EvaluationRoundType type, LocalDateTime opensAt, LocalDateTime closesAt) {
        if (type == EvaluationRoundType.MID) {
            if (space.getTeamBuildingClosesAt() == null) {
                throw SpaceException.teamBuildingNotConfigured();
            }
            if (opensAt.isBefore(space.getTeamBuildingClosesAt())) {
                throw EvaluationException.scheduleConflict();
            }
            evaluationRoundRepository.findBySpaceIdAndType(space.getId(), EvaluationRoundType.FINAL).ifPresent(finalRound -> {
                if (finalRound.getOpensAt().isBefore(closesAt)) {
                    throw EvaluationException.scheduleConflict();
                }
            });
        } else {
            EvaluationRound mid = evaluationRoundRepository.findBySpaceIdAndType(space.getId(), EvaluationRoundType.MID)
                    .orElseThrow(EvaluationException::scheduleConflict);
            if (opensAt.isBefore(mid.getClosesAt())) {
                throw EvaluationException.scheduleConflict();
            }
        }
    }

    private EvaluationRoundResponse loadRoundResponse(EvaluationRound round, UUID userId, LocalDateTime asOf) {
        EvaluationRoundParticipant participant = evaluationRoundParticipantRepository
                .findByRoundIdAndUserId(round.getId(), userId).orElse(null);
        SubmissionStatus submissionStatus;
        if (participant == null) {
            submissionStatus = SubmissionStatus.NOT_PARTICIPATING;
        } else if (participant.getSubmittedAt() == null) {
            submissionStatus = SubmissionStatus.NOT_SUBMITTED;
        } else {
            submissionStatus = SubmissionStatus.SUBMITTED;
        }
        int participantCount = (int) evaluationRoundParticipantRepository.countByRoundId(round.getId());
        return EvaluationRoundResponse.from(round, participantCount, submissionStatus, asOf,
                evaluationRoundLifecycleService.startBlockReasons(round, asOf));
    }

    private boolean requiresTeamLocksForFinalStartChange(EvaluationRound round,
                                                        UpdateEvaluationRoundRequest request, LocalDateTime asOf) {
        return round.getStatus() == EvaluationRoundStatus.DRAFT && round.getType() == EvaluationRoundType.FINAL
                && request.opensAt() != null && !request.opensAt().equals(round.getOpensAt())
                && asOf.isBefore(round.getOpensAt());
    }

    private boolean hasReachedFinalWorkCutoff(EvaluationRound round, LocalDateTime asOf) {
        return round.getType() == EvaluationRoundType.FINAL && !asOf.isBefore(round.getOpensAt());
    }

    private Space lockSpace(Long spaceId) {
        return spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private void acquireExclusiveTeamLocksInSpace(Long spaceId) {
        teamRepository.findBySpaceIdOrderByIdAsc(spaceId)
                .forEach(team -> teamLifecycleGuard.acquireExclusiveTeamLock(team.getId()));
    }

    private EvaluationRound lockRound(Long roundId) {
        return evaluationRoundRepository.findByIdForUpdate(roundId).orElseThrow(EvaluationException::roundNotFound);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private void validateNewWindow(EvaluationRoundType type, LocalDateTime opensAt, LocalDateTime closesAt,
                                   LocalDateTime now) {
        validateWindow(opensAt, closesAt, now);
        if (type == EvaluationRoundType.FINAL && opensAt.isBefore(now)) {
            throw EvaluationException.invalidWindow();
        }
    }

    private void validateWindow(LocalDateTime opensAt, LocalDateTime closesAt, LocalDateTime now) {
        if (!opensAt.isBefore(closesAt) || !closesAt.isAfter(now)) {
            throw EvaluationException.invalidWindow();
        }
    }
}
