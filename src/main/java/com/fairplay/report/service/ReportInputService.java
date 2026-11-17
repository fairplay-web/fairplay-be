package com.fairplay.report.service;

import com.fairplay.auth.entity.User;
import com.fairplay.auth.repository.UserRepository;
import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundParticipant;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.repository.EvaluationRoundParticipantRepository;
import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.evaluation.repository.PeerEvaluationRepository;
import com.fairplay.report.dto.ReportBlockReason;
import com.fairplay.report.entity.ReportSnapshot.Assignment;
import com.fairplay.report.entity.ReportSnapshot.CriteriaTotals;
import com.fairplay.report.entity.ReportSnapshot.CompletedTask;
import com.fairplay.report.entity.ReportSnapshot;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.exception.ReportException;
import com.fairplay.report.service.ReportCalculator.MemberInput;
import com.fairplay.task.entity.Task;
import com.fairplay.task.entity.TaskAssignment;
import com.fairplay.task.repository.TaskAssignmentRepository;
import com.fairplay.task.repository.TaskRepository;
import com.fairplay.team.entity.Team;
import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ReportInputService {
    private final EvaluationRoundRepository evaluationRoundRepository;
    private final EvaluationRoundParticipantRepository evaluationRoundParticipantRepository;
    private final PeerEvaluationRepository peerEvaluationRepository;
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository taskAssignmentRepository;
    private final UserRepository userRepository;
    private final ReportCalculator reportCalculator;

    record ClosedRounds(EvaluationRound mid, EvaluationRound finalRound) { }
    private record RoundInputs(EvaluationRound mid, EvaluationRound finalRound, Set<UUID> memberIds) { }
    private record RoundAssessment(RoundInputs inputs, List<ReportBlockReason> blockReasons) { }
    private record CompletedTasks(List<CompletedTask> tasks, boolean valid) { }
    private record PeerTotals(Map<UUID, CriteriaTotals> totals, boolean complete) { }
    private record CalculationInputs(RoundInputs rounds, List<CompletedTask> tasks, List<MemberInput> members,
                                     BigInteger totalWork, List<ReportBlockReason> blockReasons) {
        static CalculationInputs blocked(List<ReportBlockReason> reasons) {
            return new CalculationInputs(null, List.of(), List.of(), BigInteger.ZERO, reasons);
        }
    }

    public ReportSnapshot calculateSnapshot(Team team, ReportWeights weights) {
        CalculationInputs inputs = prepareCalculation(team, weights, loadClosedRoundsForCommand(team.getSpaceId()));
        requireGenerationReady(inputs.blockReasons());
        return new ReportSnapshot(inputs.rounds().finalRound().getClosesAt(), inputs.rounds().mid().getId(),
                inputs.rounds().finalRound().getId(), inputs.rounds().memberIds().size(), inputs.tasks(),
                reportCalculator.calculate(inputs.members(), weights, inputs.totalWork()), weights);
    }

    public void requirePublicationReady(Team team) {
        if (!publicationBlockReasons(team).isEmpty()) {
            throw ReportException.publicationBlocked();
        }
    }

    List<ReportBlockReason> publicationBlockReasons(Team team) {
        return publicationBlockReasons(team, loadClosedRoundsForCommand(team.getSpaceId()));
    }

    List<ReportBlockReason> publicationBlockReasons(Team team, ClosedRounds closedRounds) {
        return assessRounds(team, closedRounds).blockReasons();
    }

    List<ReportBlockReason> generationBlockReasons(Team team, ReportWeights weights, ClosedRounds closedRounds) {
        return prepareCalculation(team, weights, closedRounds).blockReasons();
    }

    ClosedRounds loadClosedRoundsForOverview(Long spaceId) {
        Map<EvaluationRoundType, EvaluationRound> roundsByType = evaluationRoundRepository
                .findBySpaceIdAndStatus(spaceId, EvaluationRoundStatus.CLOSED).stream()
                .collect(Collectors.toMap(EvaluationRound::getType, Function.identity()));
        return new ClosedRounds(roundsByType.get(EvaluationRoundType.MID), roundsByType.get(EvaluationRoundType.FINAL));
    }

    private ClosedRounds loadClosedRoundsForCommand(Long spaceId) {
        EvaluationRound mid = evaluationRoundRepository.findBySpaceIdAndTypeAndStatus(
                spaceId, EvaluationRoundType.MID, EvaluationRoundStatus.CLOSED).orElse(null);
        EvaluationRound finalRound = evaluationRoundRepository.findBySpaceIdAndTypeAndStatus(
                spaceId, EvaluationRoundType.FINAL, EvaluationRoundStatus.CLOSED).orElse(null);
        return new ClosedRounds(mid, finalRound);
    }

    private void requireGenerationReady(List<ReportBlockReason> reasons) {
        if (reasons.isEmpty()) return;
        if (reasons.equals(List.of(ReportBlockReason.TEAM_TOO_SMALL))) throw ReportException.teamTooSmall();
        if (reasons.contains(ReportBlockReason.REPORT_UNCALCULABLE)) throw ReportException.uncalculable();
        throw ReportException.inputIncomplete();
    }

    private RoundAssessment assessRounds(Team team, ClosedRounds closedRounds) {
        EvaluationRound mid = closedRounds.mid();
        EvaluationRound finalRound = closedRounds.finalRound();
        if (mid == null || finalRound == null) {
            return new RoundAssessment(null, List.of(ReportBlockReason.ROUNDS_NOT_CLOSED));
        }
        List<EvaluationRoundParticipant> midMembers = evaluationRoundParticipantRepository.findByRoundIdAndTeamIdOrderByUserIdAsc(mid.getId(), team.getId());
        List<EvaluationRoundParticipant> finalMembers = evaluationRoundParticipantRepository.findByRoundIdAndTeamIdOrderByUserIdAsc(finalRound.getId(), team.getId());
        Set<UUID> memberIds = midMembers.stream().map(EvaluationRoundParticipant::getUserId).collect(Collectors.toSet());
        Set<UUID> finalIds = finalMembers.stream().map(EvaluationRoundParticipant::getUserId).collect(Collectors.toSet());
        List<ReportBlockReason> reasons = new ArrayList<>();
        if (!memberIds.equals(finalIds)) reasons.add(ReportBlockReason.PARTICIPANTS_MISMATCH);
        if (memberIds.size() < 2 || finalIds.size() < 2) reasons.add(ReportBlockReason.TEAM_TOO_SMALL);
        if (midMembers.stream().anyMatch(member -> member.getSubmittedAt() == null)
                || finalMembers.stream().anyMatch(member -> member.getSubmittedAt() == null)) {
            reasons.add(ReportBlockReason.PEER_EVALUATIONS_INCOMPLETE);
        }
        return new RoundAssessment(new RoundInputs(mid, finalRound, memberIds), List.copyOf(reasons));
    }

    private CalculationInputs prepareCalculation(Team team, ReportWeights weights, ClosedRounds closedRounds) {
        RoundAssessment assessment = assessRounds(team, closedRounds);
        if (!assessment.blockReasons().isEmpty()) return CalculationInputs.blocked(assessment.blockReasons());
        RoundInputs rounds = assessment.inputs();
        CompletedTasks completed = completedTasks(team.getId(), rounds.finalRound().getClosesAt(), rounds.memberIds());
        if (!completed.valid()) return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_UNCALCULABLE));
        Map<UUID, BigInteger> workTotals = zeroTotals(rounds.memberIds());
        for (CompletedTask task : completed.tasks()) {
            for (Assignment assignment : task.assignments()) {
                BigInteger units = BigInteger.valueOf(task.weight()).multiply(BigInteger.valueOf(assignment.allocationPercent()));
                workTotals.computeIfPresent(assignment.userId(), (userId, total) -> total.add(units));
            }
        }
        PeerTotals midTotals = peerTotals(rounds.mid().getId(), team.getId(), rounds.memberIds());
        if (!midTotals.complete()) return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_INPUT_INCOMPLETE));
        PeerTotals finalTotals = peerTotals(rounds.finalRound().getId(), team.getId(), rounds.memberIds());
        if (!finalTotals.complete()) return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_INPUT_INCOMPLETE));
        Map<UUID, String> names = userRepository.findAllById(rounds.memberIds()).stream().collect(Collectors.toMap(User::getId, User::getName));
        if (names.size() != rounds.memberIds().size()) return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_INPUT_INCOMPLETE));
        List<MemberInput> inputs = rounds.memberIds().stream().map(userId -> new MemberInput(userId, names.get(userId),
                workTotals.get(userId), midTotals.totals().get(userId), finalTotals.totals().get(userId))).toList();
        BigInteger totalWork = ReportSnapshot.totalCompletedWorkUnits(completed.tasks());
        if (!reportCalculator.isCalculable(inputs, weights, totalWork)) return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_UNCALCULABLE));
        return new CalculationInputs(rounds, completed.tasks(), inputs, totalWork, List.of());
    }

    private CompletedTasks completedTasks(Long teamId, LocalDateTime cutoffAt, Set<UUID> memberIds) {
        List<Task> tasks = taskRepository.findCompletedForReport(teamId, cutoffAt);
        List<Long> taskIds = tasks.stream().map(Task::getId).toList();
        Map<Long, List<TaskAssignment>> assignments = taskAssignmentRepository.findByTaskIdInOrderByIdAsc(taskIds).stream()
                .collect(Collectors.groupingBy(TaskAssignment::getTaskId));
        List<CompletedTask> completed = new ArrayList<>();
        for (Task task : tasks) {
            List<TaskAssignment> taskAssignments = assignments.getOrDefault(task.getId(), List.of());
            if (taskAssignments.isEmpty() || taskAssignments.stream().mapToInt(TaskAssignment::getAllocationPercent).sum() != 100
                    || taskAssignments.stream().anyMatch(assignment -> !memberIds.contains(assignment.getUserId())
                            && assignment.getLeftTeamAt() == null)) {
                return new CompletedTasks(List.of(), false);
            }
            completed.add(new CompletedTask(task.getId(), task.getCompletedAt(), task.getWeight(),
                    taskAssignments.stream().sorted(Comparator.comparing(assignment -> assignment.getUserId().toString()))
                            .map(assignment -> new Assignment(assignment.getUserId(), assignment.getAllocationPercent())).toList()));
        }
        return new CompletedTasks(List.copyOf(completed), true);
    }

    private PeerTotals peerTotals(Long roundId, Long teamId, Set<UUID> memberIds) {
        Map<UUID, CriteriaTotals> totals = memberIds.stream()
                .collect(Collectors.toMap(Function.identity(), ignored -> CriteriaTotals.zero()));
        Map<UUID, Integer> responseCounts = new HashMap<>();
        for (var response : peerEvaluationRepository.findByRoundIdAndTargetTeamId(roundId, teamId)) {
            if (!memberIds.contains(response.getEvaluatorId()) || response.getEvaluatorId().equals(response.getTargetId())) return new PeerTotals(Map.of(), false);
            PeerScores scores = PeerScores.from(response.getScores());
            if (!scores.isValid()) return new PeerTotals(Map.of(), false);
            totals.compute(response.getTargetId(), (targetId, received) -> received.add(scores));
            responseCounts.merge(response.getTargetId(), 1, Integer::sum);
        }
        if (memberIds.stream().anyMatch(userId -> responseCounts.getOrDefault(userId, 0) != memberIds.size() - 1)) return new PeerTotals(Map.of(), false);
        return new PeerTotals(totals, true);
    }

    private Map<UUID, BigInteger> zeroTotals(Set<UUID> memberIds) {
        return memberIds.stream().collect(Collectors.toMap(Function.identity(), ignored -> BigInteger.ZERO));
    }

}
