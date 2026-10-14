package com.fairplay.evaluation.service;

import com.fairplay.activity.service.ActivityLogService;
import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.CreateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.request.UpdateEvaluationRoundRequest;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse;
import com.fairplay.evaluation.dto.response.EvaluationRoundResponse.SubmissionStatus;
import com.fairplay.evaluation.dto.response.PeerResponse;
import com.fairplay.evaluation.dto.response.PeerSubmissionResponse;
import com.fairplay.evaluation.dto.response.PeerTargetResponse;
import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundParticipant;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.entity.PeerEvaluation;
import com.fairplay.evaluation.exception.EvaluationException;
import com.fairplay.evaluation.repository.EvaluationRoundParticipantRepository;
import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.evaluation.repository.PeerEvaluationRepository;
import com.fairplay.space.entity.Space;
import com.fairplay.space.exception.SpaceException;
import com.fairplay.space.repository.SpaceRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembership;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class EvaluationRoundService {
    private final EvaluationRoundRepository roundRepository;
    private final EvaluationRoundParticipantRepository participantRepository;
    private final PeerEvaluationRepository peerEvaluationRepository;
    private final SpaceRepository spaceRepository;
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final UserRepository userRepository;
    private final MembershipAccess membershipAccess;
    private final ActivityLogService activityLogService;
    private final Clock clock;

    public EvaluationRoundResponse create(UUID userId, Long spaceId, CreateEvaluationRoundRequest request) {
        Space space = lockSpace(spaceId);
        membershipAccess.requireSpaceManager(spaceId, userId);
        OffsetDateTime now = now();
        validateWindow(request.opensAt(), request.closesAt(), now);
        validateSchedule(space, request.type(), request.opensAt(), request.closesAt());
        if (roundRepository.findBySpaceIdAndType(spaceId, request.type()).isPresent()) throw EvaluationException.roundConflict();
        EvaluationRound round = roundRepository.save(new EvaluationRound(spaceId, request.type(), request.opensAt(), request.closesAt()));
        activityLogService.record(userId, "EVALUATION_ROUND_CREATED", "EVALUATION_ROUND", round.getId(), Map.of(),
                Map.of("type", request.type().name(), "status", round.getStatus().name()), now);
        return response(round, userId);
    }

    @Transactional(readOnly = true)
    public List<EvaluationRoundResponse> list(UUID userId, Long spaceId) {
        membershipAccess.requireSpaceMember(spaceId, userId);
        return roundRepository.findBySpaceIdOrderByOpensAtAscIdAsc(spaceId).stream().map(round -> response(round, userId)).toList();
    }

    public EvaluationRoundResponse update(UUID userId, Long roundId, UpdateEvaluationRoundRequest request) {
        EvaluationRound round = lockRound(roundId);
        Space space = lockSpace(round.getSpaceId());
        membershipAccess.requireSpaceManager(space.getId(), userId);
        OffsetDateTime now = now();
        if (!round.getVersion().equals(request.expectedVersion())) throw SpaceException.versionConflict();
        if (round.getStatus() == EvaluationRoundStatus.DRAFT) {
            if (request.opensAt() == null) throw ApiException.invalidRequest();
            validateWindow(request.opensAt(), request.closesAt(), now);
            validateSchedule(space, round.getType(), request.opensAt(), request.closesAt());
            round.reviseDraftWindow(request.opensAt(), request.closesAt());
        } else if (round.getStatus() == EvaluationRoundStatus.OPEN) {
            if (request.opensAt() != null || !request.closesAt().isAfter(now)) throw ApiException.invalidRequest();
            round.reviseOpenClosingTime(request.closesAt(), now);
            if (!round.getOpensAt().isBefore(request.closesAt())) throw EvaluationException.invalidWindow();
        } else throw EvaluationException.invalidRoundState();
        activityLogService.record(userId, "EVALUATION_ROUND_UPDATED", "EVALUATION_ROUND", round.getId(), Map.of(),
                Map.of("status", round.getStatus().name()), now);
        roundRepository.flush();
        return response(round, userId);
    }

    public EvaluationRoundResponse open(UUID userId, Long roundId) {
        EvaluationRound round = lockRound(roundId);
        Space space = lockSpace(round.getSpaceId());
        membershipAccess.requireSpaceManager(space.getId(), userId);
        OffsetDateTime now = now();
        if (round.getType() == EvaluationRoundType.MID) openMidRound(round, space, now);
        else openFinalRound(round, now);
        round.open(now);
        activityLogService.record(userId, "EVALUATION_ROUND_OPENED", "EVALUATION_ROUND", round.getId(), Map.of(),
                Map.of("status", round.getStatus().name()), now);
        roundRepository.flush();
        return response(round, userId);
    }

    public List<PeerTargetResponse> getTargets(UUID userId, Long roundId) {
        EvaluationRound round = lockRound(roundId);
        round.requireOpenBeforeClosingTime(now());
        EvaluationRoundParticipant evaluator = participantRepository.findByRoundIdAndUserId(roundId, userId)
                .orElseThrow(ApiException::forbidden);
        Map<UUID, PeerEvaluation> evaluations = peerEvaluationRepository.findByRoundIdAndEvaluatorIdOrderByTargetIdAsc(roundId, userId).stream()
                .collect(Collectors.toMap(PeerEvaluation::getTargetId, Function.identity()));
        Map<UUID, String> names = names(participantRepository.findByRoundIdAndTeamIdOrderByUserIdAsc(roundId, evaluator.getTeamId()));
        return participantRepository.findByRoundIdAndTeamIdOrderByUserIdAsc(roundId, evaluator.getTeamId()).stream()
                .filter(participant -> !participant.getUserId().equals(userId))
                .map(participant -> new PeerTargetResponse(participant.getUserId(), names.get(participant.getUserId()), participant.getTeamId(),
                        evaluations.containsKey(participant.getUserId()), evaluator.getSubmittedAt())).toList();
    }

    @Transactional(readOnly = true)
    public List<PeerResponse> getMyResponses(UUID userId, Long roundId) {
        roundRepository.findById(roundId).orElseThrow(EvaluationException::roundNotFound);
        EvaluationRoundParticipant participant = participantRepository.findByRoundIdAndUserId(roundId, userId)
                .orElseThrow(ApiException::forbidden);
        return peerEvaluationRepository.findByRoundIdAndEvaluatorIdOrderByTargetIdAsc(roundId, userId).stream()
                .map(evaluation -> PeerResponse.from(evaluation, participant.getSubmittedAt())).toList();
    }

    public PeerResponse saveResponse(UUID userId, Long roundId, UUID targetId, SavePeerResponseRequest request) {
        EvaluationRound round = lockRound(roundId);
        round.requireOpenBeforeClosingTime(now());
        EvaluationRoundParticipant evaluator = participantRepository.findByRoundIdAndUserId(roundId, userId)
                .orElseThrow(ApiException::forbidden);
        if (evaluator.getSubmittedAt() != null) throw EvaluationException.alreadySubmitted();
        EvaluationRoundParticipant target = participantRepository.findByRoundIdAndUserId(roundId, targetId).orElseThrow(EvaluationException::invalidPeerTarget);
        if (target.getTeamId().equals(evaluator.getTeamId()) && !targetId.equals(userId)) {
            PeerScores scores = request.scores();
            String reason = normalizeReason(request.reason());
            if (!scores.isValid() || (scores.requiresReason() && (reason == null || reason.length() < 10))) throw EvaluationException.invalidScores();
            OffsetDateTime now = now();
            PeerEvaluation evaluation = peerEvaluationRepository.findByRoundIdAndEvaluatorIdAndTargetId(roundId, userId, targetId)
                    .orElseGet(() -> new PeerEvaluation(roundId, userId, targetId, scores.toMap(), reason, now));
            evaluation.revise(scores.toMap(), reason, now);
            peerEvaluationRepository.save(evaluation);
            return PeerResponse.from(evaluation, null);
        }
        throw EvaluationException.invalidPeerTarget();
    }

    public PeerSubmissionResponse submit(UUID userId, Long roundId) {
        EvaluationRound round = lockRound(roundId);
        EvaluationRoundParticipant participant = participantRepository.findByRoundIdAndUserId(roundId, userId)
                .orElseThrow(ApiException::forbidden);
        if (participant.getSubmittedAt() != null) return new PeerSubmissionResponse(roundId, participant.getSubmittedAt());
        round.requireOpenBeforeClosingTime(now());
        long targetCount = participantRepository.findByRoundIdAndTeamIdOrderByUserIdAsc(roundId, participant.getTeamId()).stream()
                .filter(target -> !target.getUserId().equals(userId)).count();
        if (peerEvaluationRepository.findByRoundIdAndEvaluatorIdOrderByTargetIdAsc(roundId, userId).size() != targetCount) throw EvaluationException.responsesIncomplete();
        OffsetDateTime submittedAt = now();
        participant.submit(submittedAt);
        return new PeerSubmissionResponse(roundId, submittedAt);
    }

    @Scheduled(fixedDelay = 30000)
    public void closeExpiredRounds() {
        for (EvaluationRound candidate : roundRepository.findByStatusAndClosesAtLessThanEqual(EvaluationRoundStatus.OPEN, now())) {
            EvaluationRound round = roundRepository.findByIdForUpdate(candidate.getId()).orElse(null);
            if (round != null) round.closeIfExpired(now());
        }
    }

    private void openMidRound(EvaluationRound round, Space space, OffsetDateTime now) {
        if (space.getTeamBuildingClosesAt() == null) throw SpaceException.teamBuildingNotConfigured();
        if (now.isBefore(space.getTeamBuildingClosesAt())) throw EvaluationException.teamBuildingOpen();
        List<Team> teams = teamRepository.findBySpaceIdOrderByCreatedAtDescIdDesc(space.getId());
        if (teams.isEmpty()) throw EvaluationException.participantsEmpty();
        List<EvaluationRoundParticipant> participants = teams.stream().flatMap(team -> {
            List<TeamMembership> members = teamMembershipRepository.findByTeamIdAndStatus(team.getId(), TeamMembershipStatus.APPROVED);
            if (members.size() < 2) throw EvaluationException.teamTooSmall();
            return members.stream().map(member -> new EvaluationRoundParticipant(round.getId(), member.getUserId(), team.getId()));
        }).toList();
        participantRepository.saveAll(participants);
        space.lockMembership(now);
    }

    private void openFinalRound(EvaluationRound round, OffsetDateTime now) {
        EvaluationRound mid = roundRepository.findBySpaceIdAndType(round.getSpaceId(), EvaluationRoundType.MID)
                .orElseThrow(EvaluationException::midNotClosed);
        mid.closeIfExpired(now);
        if (mid.getStatus() != EvaluationRoundStatus.CLOSED) throw EvaluationException.midNotClosed();
        List<EvaluationRoundParticipant> participants = participantRepository.findByRoundIdOrderByUserIdAsc(mid.getId());
        if (participants.isEmpty()) throw EvaluationException.midNotClosed();
        participantRepository.saveAll(participants.stream()
                .map(participant -> new EvaluationRoundParticipant(round.getId(), participant.getUserId(), participant.getTeamId())).toList());
    }

    private void validateSchedule(Space space, EvaluationRoundType type, OffsetDateTime opensAt, OffsetDateTime closesAt) {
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

    private EvaluationRoundResponse response(EvaluationRound round, UUID userId) {
        EvaluationRoundParticipant participant = participantRepository.findByRoundIdAndUserId(round.getId(), userId).orElse(null);
        SubmissionStatus status = participant == null ? SubmissionStatus.NOT_PARTICIPATING
                : participant.getSubmittedAt() == null ? SubmissionStatus.NOT_SUBMITTED : SubmissionStatus.SUBMITTED;
        return EvaluationRoundResponse.from(round, (int) participantRepository.countByRoundId(round.getId()), status);
    }

    private Map<UUID, String> names(List<EvaluationRoundParticipant> participants) {
        return userRepository.findAllById(participants.stream().map(EvaluationRoundParticipant::getUserId).toList()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
    }
    private Space lockSpace(Long spaceId) { return spaceRepository.findByIdForUpdate(spaceId).orElseThrow(SpaceException::spaceNotFound); }
    private EvaluationRound lockRound(Long roundId) { return roundRepository.findByIdForUpdate(roundId).orElseThrow(EvaluationException::roundNotFound); }
    private OffsetDateTime now() { return OffsetDateTime.now(clock); }
    private void validateWindow(OffsetDateTime opensAt, OffsetDateTime closesAt, OffsetDateTime now) {
        if (!opensAt.isBefore(closesAt) || !closesAt.isAfter(now)) throw EvaluationException.invalidWindow();
    }
    private String normalizeReason(String reason) {
        if (reason == null) return null;
        String normalized = reason.strip();
        if (normalized.isEmpty()) return null;
        if (normalized.length() > 500) throw EvaluationException.invalidScores();
        return normalized;
    }
}
