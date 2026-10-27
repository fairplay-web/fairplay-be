package com.fairplay.evaluation.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.notification.NotificationEvents;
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
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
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
    private final EvaluationRoundRepository roundRepository;
    private final EvaluationRoundParticipantRepository participantRepository;
    private final SpaceRepository spaceRepository;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final MembershipAccess membershipAccess;
    private final ActivityLogService activityLogService;
    private final Clock clock;
    private final NotificationEvents notifications;

    public EvaluationRoundResponse create(UUID userId, Long spaceId, CreateEvaluationRoundRequest request) {
        Space space = lockSpace(spaceId);
        membershipAccess.requireSpaceManager(spaceId, userId);
        LocalDateTime now = now();
        validateWindow(request.opensAt(), request.closesAt(), now);
        validateSchedule(space, request.type(), request.opensAt(), request.closesAt());
        if (roundRepository.findBySpaceIdAndType(spaceId, request.type()).isPresent()) {
            throw EvaluationException.roundConflict();
        }
        EvaluationRound round = roundRepository.save(new EvaluationRound(
                spaceId, request.type(), request.opensAt(), request.closesAt()));
        activityLogService.record(userId, "EVALUATION_ROUND_CREATED", "EVALUATION_ROUND", round.getId(), Map.of(),
                Map.of("type", request.type().name(), "status", round.getStatus().name()), now);
        return loadRoundResponse(round, userId, now);
    }

    @Transactional(readOnly = true)
    public List<EvaluationRoundResponse> list(UUID userId, Long spaceId) {
        membershipAccess.requireSpaceMember(spaceId, userId);
        LocalDateTime asOf = now();
        return roundRepository.findBySpaceIdOrderByOpensAtAscIdAsc(spaceId).stream()
                .map(round -> loadRoundResponse(round, userId, asOf)).toList();
    }

    public EvaluationRoundResponse update(UUID userId, Long roundId, UpdateEvaluationRoundRequest request) {
        EvaluationRound round = lockRound(roundId);
        Space space = lockSpace(round.getSpaceId());
        membershipAccess.requireSpaceManager(space.getId(), userId);
        LocalDateTime now = now();
        if (!round.getVersion().equals(request.expectedVersion())) throw SpaceException.versionConflict();
        switch (round.getStatus()) {
            case DRAFT -> updateDraftSchedule(round, space, request, now);
            case OPEN -> updateOpenSchedule(round, space, request, now);
            case CLOSED -> throw EvaluationException.invalidRoundState();
        }
        activityLogService.record(userId, "EVALUATION_ROUND_UPDATED", "EVALUATION_ROUND", round.getId(), Map.of(),
                Map.of("status", round.getStatus().name()), now);
        roundRepository.flush();
        return loadRoundResponse(round, userId, now);
    }

    public EvaluationRoundResponse open(UUID userId, Long roundId) {
        EvaluationRound round = lockRound(roundId);
        Space space = lockSpace(round.getSpaceId());
        membershipAccess.requireSpaceManager(space.getId(), userId);
        LocalDateTime now = now();
        if (round.getType() == EvaluationRoundType.MID) openMidRound(round, space, now);
        else openFinalRound(round, now);
        round.open(now);
        activityLogService.record(userId, "EVALUATION_ROUND_OPENED", "EVALUATION_ROUND", round.getId(), Map.of(),
                Map.of("status", round.getStatus().name()), now);
        roundRepository.flush();
        notifications.roundOpened(userId, roundId, round.getSpaceId());
        return loadRoundResponse(round, userId, now);
    }

    private void updateDraftSchedule(EvaluationRound round, Space space,
                                     UpdateEvaluationRoundRequest request, LocalDateTime now) {
        if (request.opensAt() == null) throw ApiException.invalidRequest();
        validateWindow(request.opensAt(), request.closesAt(), now);
        validateSchedule(space, round.getType(), request.opensAt(), request.closesAt());
        round.reviseDraftWindow(request.opensAt(), request.closesAt());
    }

    private void updateOpenSchedule(EvaluationRound round, Space space,
                                    UpdateEvaluationRoundRequest request, LocalDateTime now) {
        if (request.opensAt() != null || !request.closesAt().isAfter(now)) throw ApiException.invalidRequest();
        round.reviseOpenClosingTime(request.closesAt(), now);
        if (!round.getOpensAt().isBefore(request.closesAt())) throw EvaluationException.invalidWindow();
        validateSchedule(space, round.getType(), round.getOpensAt(), request.closesAt());
    }

    private void openMidRound(EvaluationRound round, Space space, LocalDateTime now) {
        if (space.getTeamBuildingClosesAt() == null) throw SpaceException.teamBuildingNotConfigured();
        if (now.isBefore(space.getTeamBuildingClosesAt())) throw EvaluationException.teamBuildingOpen();
        List<Team> teams = teamRepository.findBySpaceIdOrderByCreatedAtDescIdDesc(space.getId());
        if (teams.isEmpty()) throw EvaluationException.participantsEmpty();
        List<EvaluationRoundParticipant> participants = teams.stream().flatMap(team -> {
            List<TeamMembership> members = teamMembershipRepository
                    .findByTeamIdAndStatus(team.getId(), TeamMembershipStatus.APPROVED);
            if (members.size() < 2) throw EvaluationException.teamTooSmall();
            return members.stream()
                    .map(member -> new EvaluationRoundParticipant(round.getId(), member.getUserId(), team.getId()));
        }).toList();
        participantRepository.saveAll(participants);
        space.lockMembership(now);
    }

    private void openFinalRound(EvaluationRound round, LocalDateTime now) {
        EvaluationRound mid = roundRepository.findBySpaceIdAndType(round.getSpaceId(), EvaluationRoundType.MID)
                .orElseThrow(EvaluationException::midNotClosed);
        mid.closeIfExpired(now);
        if (mid.getStatus() != EvaluationRoundStatus.CLOSED) throw EvaluationException.midNotClosed();
        List<EvaluationRoundParticipant> participants = participantRepository.findByRoundIdOrderByUserIdAsc(mid.getId());
        if (participants.isEmpty()) throw EvaluationException.midNotClosed();
        participantRepository.saveAll(participants.stream()
                .map(participant -> new EvaluationRoundParticipant(
                        round.getId(), participant.getUserId(), participant.getTeamId())).toList());
    }

    private void validateSchedule(Space space, EvaluationRoundType type, LocalDateTime opensAt, LocalDateTime closesAt) {
        if (type == EvaluationRoundType.MID) {
            if (space.getTeamBuildingClosesAt() == null) throw SpaceException.teamBuildingNotConfigured();
            if (opensAt.isBefore(space.getTeamBuildingClosesAt())) throw EvaluationException.scheduleConflict();
            roundRepository.findBySpaceIdAndType(space.getId(), EvaluationRoundType.FINAL).ifPresent(finalRound -> {
                if (finalRound.getOpensAt().isBefore(closesAt)) throw EvaluationException.scheduleConflict();
            });
        } else {
            EvaluationRound mid = roundRepository.findBySpaceIdAndType(space.getId(), EvaluationRoundType.MID)
                    .orElseThrow(EvaluationException::scheduleConflict);
            if (opensAt.isBefore(mid.getClosesAt())) throw EvaluationException.scheduleConflict();
        }
    }

    private EvaluationRoundResponse loadRoundResponse(EvaluationRound round, UUID userId, LocalDateTime asOf) {
        EvaluationRoundParticipant participant = participantRepository
                .findByRoundIdAndUserId(round.getId(), userId).orElse(null);
        SubmissionStatus status = participant == null ? SubmissionStatus.NOT_PARTICIPATING
                : participant.getSubmittedAt() == null ? SubmissionStatus.NOT_SUBMITTED : SubmissionStatus.SUBMITTED;
        return EvaluationRoundResponse.from(round, (int) participantRepository.countByRoundId(round.getId()), status, asOf);
    }

    private Space lockSpace(Long spaceId) {
        return spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound);
    }

    private EvaluationRound lockRound(Long roundId) {
        return roundRepository.findByIdForUpdate(roundId).orElseThrow(EvaluationException::roundNotFound);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private void validateWindow(LocalDateTime opensAt, LocalDateTime closesAt, LocalDateTime now) {
        if (!opensAt.isBefore(closesAt) || !closesAt.isAfter(now)) throw EvaluationException.invalidWindow();
    }
}
