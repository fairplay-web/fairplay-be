package com.fairplay.evaluation.service;

import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.common.api.ApiException;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.dto.response.MidFeedbackMember;
import com.fairplay.evaluation.dto.response.MidFeedbackResponse;
import com.fairplay.evaluation.dto.response.MidFeedbackWorkSummary;
import com.fairplay.evaluation.dto.response.PeerScoreAverages;
import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundParticipant;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.entity.PeerEvaluation;
import com.fairplay.evaluation.exception.EvaluationException;
import com.fairplay.evaluation.repository.EvaluationRoundParticipantRepository;
import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.evaluation.repository.PeerEvaluationRepository;
import com.fairplay.evaluation.repository.MidFeedbackWorkSnapshotRepository;
import com.fairplay.space.entity.SpaceMemberRole;
import com.fairplay.space.repository.SpaceMembershipRepository;
import com.fairplay.team.entity.Team;
import com.fairplay.team.entity.TeamMembershipStatus;
import com.fairplay.team.exception.TeamException;
import com.fairplay.team.repository.TeamMembershipRepository;
import com.fairplay.team.repository.TeamRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class MidFeedbackService {
    private final TeamRepository teamRepository;
    private final TeamMembershipRepository teamMembershipRepository;
    private final SpaceMembershipRepository spaceMembershipRepository;
    private final EvaluationRoundRepository evaluationRoundRepository;
    private final EvaluationRoundParticipantRepository evaluationRoundParticipantRepository;
    private final PeerEvaluationRepository peerEvaluationRepository;
    private final UserRepository userRepository;
    private final Clock clock;
    private final EvaluationRoundLifecycleService evaluationRoundLifecycleService;
    private final MidFeedbackWorkSnapshotRepository midFeedbackWorkSnapshotRepository;

    public MidFeedbackResponse getFeedback(UUID userId, Long teamId) {
        Team team = teamRepository.findById(teamId).orElseThrow(TeamException::teamNotFound);
        boolean isManager = spaceMembershipRepository.existsBySpaceIdAndUserIdAndRole(
                team.getSpaceId(), userId, SpaceMemberRole.MANAGER);
        requireFeedbackAccess(userId, teamId, isManager);

        EvaluationRound mid = evaluationRoundRepository.findBySpaceIdAndTypeForUpdate(team.getSpaceId(), EvaluationRoundType.MID)
                .orElseThrow(EvaluationException::roundNotFound);
        LocalDateTime asOf = LocalDateTime.now(clock);
        evaluationRoundLifecycleService.closeLockedRound(mid, asOf);
        if (mid.getStatus() != EvaluationRoundStatus.CLOSED) throw EvaluationException.midFeedbackNotReady();

        List<EvaluationRoundParticipant> participants = evaluationRoundParticipantRepository
                .findByRoundIdAndTeamIdOrderByUserIdAsc(mid.getId(), teamId);
        requireFeedbackParticipants(userId, isManager, participants);
        Map<UUID, MidFeedbackWorkSummary> summaries = mid.getWorkSnapshotAt() == null
                ? Map.of() : midFeedbackWorkSnapshotRepository.findTeam(mid.getId(), teamId);
        List<MidFeedbackMember> members = loadFeedbackMembers(mid.getId(), teamId, userId, isManager, participants, summaries);
        return new MidFeedbackResponse(mid.getId(), teamId, asOf, mid.getWorkSnapshotAt(), members);
    }

    private void requireFeedbackAccess(UUID userId, Long teamId, boolean isManager) {
        if (!isManager && !teamMembershipRepository.existsByTeamIdAndUserIdAndStatus(
                teamId, userId, TeamMembershipStatus.APPROVED)) {
            throw ApiException.forbidden();
        }
    }

    private void requireFeedbackParticipants(UUID userId, boolean isManager,
                                             List<EvaluationRoundParticipant> participants) {
        if (!isManager && participants.stream().noneMatch(participant -> participant.getUserId().equals(userId))) {
            throw ApiException.forbidden();
        }
        if (participants.isEmpty() || participants.stream().anyMatch(participant -> participant.getSubmittedAt() == null)) {
            throw EvaluationException.midFeedbackNotReady();
        }
    }

    private List<MidFeedbackMember> loadFeedbackMembers(Long roundId, Long teamId, UUID userId, boolean isManager,
                                                        List<EvaluationRoundParticipant> participants,
                                                        Map<UUID, MidFeedbackWorkSummary> summaries) {
        Map<UUID, String> namesByUserId = userRepository.findAllById(participants.stream()
                        .map(EvaluationRoundParticipant::getUserId).toList()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
        Map<UUID, List<PeerEvaluation>> evaluationsByTarget = peerEvaluationRepository
                .findByRoundIdAndTargetTeamId(roundId, teamId).stream()
                .collect(Collectors.groupingBy(PeerEvaluation::getTargetId));
        return participants.stream()
                .filter(participant -> isManager || participant.getUserId().equals(userId))
                .map(participant -> feedbackMember(participant, namesByUserId.get(participant.getUserId()),
                        evaluationsByTarget.getOrDefault(participant.getUserId(), List.of()), summaries.get(participant.getUserId())))
                .toList();
    }

    private MidFeedbackMember feedbackMember(EvaluationRoundParticipant participant, String name,
                                             List<PeerEvaluation> evaluations, MidFeedbackWorkSummary workSummary) {
        ScoreTotals totals = evaluations.stream().map(evaluation -> PeerScores.from(evaluation.getScores()))
                .collect(ScoreTotals::new, ScoreTotals::add, ScoreTotals::combine);
        int evaluationCount = evaluations.size();
        PeerScoreAverages averages = new PeerScoreAverages(
                totals.averageTaskExecution(evaluationCount), totals.averageResponsibility(evaluationCount),
                totals.averageCollaboration(evaluationCount), totals.averageCommunication(evaluationCount));
        return new MidFeedbackMember(participant.getUserId(), name, evaluationCount,
                averages, totals.improvementGuidance(evaluationCount), workSummary);
    }

    private static class ScoreTotals {
        private int taskExecution;
        private int responsibility;
        private int collaboration;
        private int communication;

        void add(PeerScores scores) {
            taskExecution += scores.taskExecution();
            responsibility += scores.responsibility();
            collaboration += scores.collaboration();
            communication += scores.communication();
        }

        void combine(ScoreTotals other) {
            taskExecution += other.taskExecution;
            responsibility += other.responsibility;
            collaboration += other.collaboration;
            communication += other.communication;
        }

        BigDecimal averageTaskExecution(int count) {
            return average(taskExecution, count);
        }
        BigDecimal averageResponsibility(int count) {
            return average(responsibility, count);
        }
        BigDecimal averageCollaboration(int count) {
            return average(collaboration, count);
        }
        BigDecimal averageCommunication(int count) {
            return average(communication, count);
        }

        List<String> improvementGuidance(int count) {
            return Stream.of(
                            guidance(taskExecution, count, "완료 조건과 수행 결과를 점검해보세요."),
                            guidance(responsibility, count, "기한과 지연 가능성을 미리 공유해보세요."),
                            guidance(collaboration, count, "역할을 조율하고 팀원의 작업을 지원해보세요."),
                            guidance(communication, count, "진행 상황과 의견을 필요한 때 공유해보세요."))
                    .filter(Objects::nonNull).toList();
        }

        private BigDecimal average(int total, int count) {
            return BigDecimal.valueOf(total).divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
        }

        private String guidance(int total, int count, String message) {
            return total < count * 3 ? message : null;
        }
    }
}
