package com.fairplay.evaluation.service;

import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.request.SavePeerResponseRequest;
import com.fairplay.evaluation.dto.response.PeerResponse;
import com.fairplay.evaluation.dto.response.PeerSubmissionResponse;
import com.fairplay.evaluation.dto.response.PeerTargetResponse;
import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundParticipant;
import com.fairplay.evaluation.entity.PeerEvaluation;
import com.fairplay.evaluation.exception.EvaluationException;
import com.fairplay.evaluation.repository.EvaluationRoundParticipantRepository;
import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.evaluation.repository.PeerEvaluationRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class PeerEvaluationService {
    private final EvaluationRoundRepository evaluationRoundRepository;
    private final EvaluationRoundParticipantRepository evaluationRoundParticipantRepository;
    private final PeerEvaluationRepository peerEvaluationRepository;
    private final UserRepository userRepository;
    private final Clock clock;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<PeerTargetResponse> getTargets(UUID userId, Long roundId) {
        EvaluationRound round = evaluationRoundRepository.findById(roundId).orElseThrow(EvaluationException::roundNotFound);
        round.requireOpenBeforeClosingTime(LocalDateTime.now(clock));
        EvaluationRoundParticipant evaluator = requireParticipant(roundId, userId);
        Map<UUID, PeerEvaluation> evaluationsByTargetId = peerEvaluationRepository
                .findByRoundIdAndEvaluatorIdOrderByTargetIdAsc(roundId, userId).stream()
                .collect(Collectors.toMap(PeerEvaluation::getTargetId, Function.identity()));
        List<EvaluationRoundParticipant> teamParticipants = evaluationRoundParticipantRepository
                .findByRoundIdAndTeamIdOrderByUserIdAsc(roundId, evaluator.getTeamId());
        Map<UUID, String> namesByUserId = participantNames(teamParticipants);
        return teamParticipants.stream()
                .filter(participant -> !participant.getUserId().equals(userId))
                .map(participant -> new PeerTargetResponse(participant.getUserId(),
                        namesByUserId.get(participant.getUserId()), participant.getTeamId(),
                        evaluationsByTargetId.containsKey(participant.getUserId()), evaluator.getSubmittedAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<PeerResponse> getMyResponses(UUID userId, Long roundId) {
        evaluationRoundRepository.findById(roundId).orElseThrow(EvaluationException::roundNotFound);
        EvaluationRoundParticipant participant = requireParticipant(roundId, userId);
        return peerEvaluationRepository.findByRoundIdAndEvaluatorIdOrderByTargetIdAsc(roundId, userId).stream()
                .map(evaluation -> PeerResponse.from(evaluation, participant.getSubmittedAt()))
                .toList();
    }

    public PeerResponse saveResponse(UUID userId, Long roundId, UUID targetId, SavePeerResponseRequest request) {
        EvaluationRound round = lockRound(roundId);
        round.requireOpenBeforeClosingTime(LocalDateTime.now(clock));
        EvaluationRoundParticipant evaluator = requireParticipant(roundId, userId);
        if (evaluator.getSubmittedAt() != null) throw EvaluationException.alreadySubmitted();
        EvaluationRoundParticipant target = evaluationRoundParticipantRepository.findByRoundIdAndUserId(roundId, targetId)
                .orElseThrow(EvaluationException::invalidPeerTarget);
        if (!target.getTeamId().equals(evaluator.getTeamId()) || targetId.equals(userId)) {
            throw EvaluationException.invalidPeerTarget();
        }

        PeerScores scores = request.scores();
        String reason = normalizeReason(request.reason());
        if (!scores.isValid() || (scores.requiresReason() && (reason == null || reason.length() < 10))) {
            throw EvaluationException.invalidScores();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        PeerEvaluation evaluation = peerEvaluationRepository
                .findByRoundIdAndEvaluatorIdAndTargetId(roundId, userId, targetId)
                .orElseGet(() -> new PeerEvaluation(roundId, userId, targetId, scores.toMap(), reason, now));
        evaluation.revise(scores.toMap(), reason, now);
        peerEvaluationRepository.save(evaluation);
        return PeerResponse.from(evaluation, null);
    }

    public PeerSubmissionResponse submit(UUID userId, Long roundId) {
        EvaluationRound round = lockRound(roundId);
        EvaluationRoundParticipant participant = requireParticipant(roundId, userId);
        if (participant.getSubmittedAt() != null) {
            return new PeerSubmissionResponse(roundId, participant.getSubmittedAt());
        }
        round.requireOpenBeforeClosingTime(LocalDateTime.now(clock));
        long targetCount = evaluationRoundParticipantRepository
                .findByRoundIdAndTeamIdOrderByUserIdAsc(roundId, participant.getTeamId()).stream()
                .filter(target -> !target.getUserId().equals(userId))
                .count();
        int savedResponseCount = peerEvaluationRepository
                .findByRoundIdAndEvaluatorIdOrderByTargetIdAsc(roundId, userId).size();
        if (savedResponseCount != targetCount) throw EvaluationException.responsesIncomplete();
        LocalDateTime submittedAt = LocalDateTime.now(clock);
        participant.submit(submittedAt);
        return new PeerSubmissionResponse(roundId, submittedAt);
    }

    private EvaluationRound lockRound(Long roundId) {
        return evaluationRoundRepository.findByIdForUpdate(roundId).orElseThrow(EvaluationException::roundNotFound);
    }

    private EvaluationRoundParticipant requireParticipant(Long roundId, UUID userId) {
        return evaluationRoundParticipantRepository.findByRoundIdAndUserId(roundId, userId).orElseThrow(ApiException::forbidden);
    }

    private Map<UUID, String> participantNames(List<EvaluationRoundParticipant> participants) {
        return userRepository.findAllById(participants.stream().map(EvaluationRoundParticipant::getUserId).toList())
                .stream().collect(Collectors.toMap(User::getId, User::getName));
    }

    private String normalizeReason(String reason) {
        if (reason == null) return null;
        String normalizedReason = reason.strip();
        if (normalizedReason.isEmpty()) return null;
        if (normalizedReason.length() > 500) throw EvaluationException.invalidScores();
        return normalizedReason;
    }
}
