package com.fairplay.evaluation.service;

import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.auth.security.MembershipAccess;
import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.response.ManagerPeerEvaluationResponse;
import com.fairplay.evaluation.dto.response.ManagerPeerEvaluationResponse.Response;
import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundParticipant;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.PeerEvaluation;
import com.fairplay.evaluation.exception.EvaluationException;
import com.fairplay.evaluation.repository.EvaluationRoundParticipantRepository;
import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.evaluation.repository.PeerEvaluationRepository;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamRepository;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ManagerPeerEvaluationService {
    private final EvaluationRoundRepository evaluationRoundRepository;
    private final TeamRepository teamRepository;
    private final MembershipAccess membershipAccess;
    private final EvaluationRoundParticipantRepository evaluationRoundParticipantRepository;
    private final PeerEvaluationRepository peerEvaluationRepository;
    private final UserRepository userRepository;

    public ManagerPeerEvaluationResponse getResponses(UUID userId, Long roundId, Long teamId) {
        EvaluationRound round = evaluationRoundRepository.findById(roundId).orElseThrow(EvaluationException::roundNotFound);
        membershipAccess.requireSpaceManager(round.getSpaceId(), userId);
        Long teamSpaceId = teamRepository.findSpaceIdById(teamId).orElseThrow(TeamException::teamNotFound);
        if (!round.getSpaceId().equals(teamSpaceId)) throw ApiException.forbidden();
        if (round.getStatus() != EvaluationRoundStatus.CLOSED) throw EvaluationException.roundNotClosed();

        List<EvaluationRoundParticipant> participants = evaluationRoundParticipantRepository
                .findByRoundIdAndTeamIdOrderByUserIdAsc(roundId, teamId);
        Map<UUID, LocalDateTime> submissions = participants.stream()
                .filter(participant -> participant.getSubmittedAt() != null)
                .collect(Collectors.toMap(EvaluationRoundParticipant::getUserId, EvaluationRoundParticipant::getSubmittedAt));
        Map<UUID, String> names = userRepository.findAllById(participants.stream()
                        .map(EvaluationRoundParticipant::getUserId).toList()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
        List<Response> responses = peerEvaluationRepository.findSubmittedByRoundIdAndTeamId(roundId, teamId).stream()
                .sorted(Comparator.comparing((PeerEvaluation response) -> response.getEvaluatorId().toString())
                        .thenComparing(response -> response.getTargetId().toString()))
                .map(response -> new Response(response.getEvaluatorId(), names.get(response.getEvaluatorId()),
                        response.getTargetId(), names.get(response.getTargetId()), PeerScores.from(response.getScores()),
                        response.getReason(), submissions.get(response.getEvaluatorId())))
                .toList();
        return new ManagerPeerEvaluationResponse(roundId, round.getType(), teamId, participants.size(), submissions.size(),
                participants.size() - submissions.size(), responses);
    }
}
