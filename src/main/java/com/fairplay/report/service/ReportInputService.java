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

    record ClosedRounds(EvaluationRound mid, EvaluationRound finalRound,
                        Map<RoundTeam, List<EvaluationRoundParticipant>> participantsByRoundAndTeam) {
        private List<EvaluationRoundParticipant> participants(Long roundId, Long teamId) {
            return participantsByRoundAndTeam.getOrDefault(new RoundTeam(roundId, teamId), List.of());
        }
    }
    private record RoundTeam(Long roundId, Long teamId) { }
    private record RoundInputs(EvaluationRound mid, EvaluationRound finalRound, Set<UUID> memberIds) { }
    private record RoundAssessment(RoundInputs inputs, List<ReportBlockReason> blockReasons) { }
    private record CompletedTasks(List<CompletedTask> tasks, boolean valid) { }
    private record PeerTotals(Map<UUID, CriteriaTotals> totalsByTargetId, boolean complete) { }
    private record CalculationInputs(RoundInputs rounds, List<CompletedTask> tasks, List<MemberInput> members,
                                     BigInteger totalWork, List<ReportBlockReason> blockReasons) {
        static CalculationInputs blocked(List<ReportBlockReason> reasons) {
            return new CalculationInputs(null, List.of(), List.of(), BigInteger.ZERO, reasons);
        }
    }

    ReportSnapshot calculateSnapshot(Team team, ReportWeights weights, ClosedRounds closedRounds) {
        CalculationInputs inputs = prepareCalculation(team, weights, closedRounds);
        requireGenerationReady(inputs.blockReasons());
        return new ReportSnapshot(inputs.rounds().finalRound().reportCutoffAt(), inputs.rounds().mid().getId(),
                inputs.rounds().finalRound().getId(), inputs.rounds().memberIds().size(), inputs.tasks(),
                reportCalculator.calculate(inputs.members(), weights, inputs.totalWork()), weights);
    }

    List<ReportBlockReason> generationBlockReasons(Team team, ReportWeights weights, ClosedRounds closedRounds) {
        return prepareCalculation(team, weights, closedRounds).blockReasons();
    }

    ClosedRounds loadClosedRounds(Long spaceId) {
        Map<EvaluationRoundType, EvaluationRound> roundsByType = evaluationRoundRepository
                .findBySpaceIdAndStatus(spaceId, EvaluationRoundStatus.CLOSED).stream()
                .collect(Collectors.toMap(EvaluationRound::getType, Function.identity()));
        EvaluationRound mid = roundsByType.get(EvaluationRoundType.MID);
        EvaluationRound finalRound = roundsByType.get(EvaluationRoundType.FINAL);
        if (mid == null || finalRound == null) {
            return new ClosedRounds(mid, finalRound, Map.of());
        }

        Map<RoundTeam, List<EvaluationRoundParticipant>> participantsByRoundAndTeam = evaluationRoundParticipantRepository
                .findByRoundIdIn(List.of(mid.getId(), finalRound.getId())).stream()
                .collect(Collectors.groupingBy(participant -> new RoundTeam(participant.getRoundId(), participant.getTeamId())));
        return new ClosedRounds(mid, finalRound, participantsByRoundAndTeam);
    }

    private void requireGenerationReady(List<ReportBlockReason> reasons) {
        if (reasons.isEmpty()) {
            return;
        }
        if (reasons.equals(List.of(ReportBlockReason.TEAM_TOO_SMALL))) {
            throw ReportException.teamTooSmall();
        }
        if (reasons.contains(ReportBlockReason.REPORT_UNCALCULABLE)) {
            throw ReportException.uncalculable();
        }
        throw ReportException.inputIncomplete();
    }

    private RoundAssessment assessRounds(Team team, ClosedRounds closedRounds) {
        EvaluationRound mid = closedRounds.mid();
        EvaluationRound finalRound = closedRounds.finalRound();
        if (mid == null || finalRound == null) {
            return new RoundAssessment(null, List.of(ReportBlockReason.ROUNDS_NOT_CLOSED));
        }
        List<EvaluationRoundParticipant> midParticipants = closedRounds.participants(mid.getId(), team.getId());
        List<EvaluationRoundParticipant> finalParticipants = closedRounds.participants(finalRound.getId(), team.getId());
        Set<UUID> midMemberIds = midParticipants.stream().map(EvaluationRoundParticipant::getUserId)
                .collect(Collectors.toSet());
        Set<UUID> finalMemberIds = finalParticipants.stream().map(EvaluationRoundParticipant::getUserId)
                .collect(Collectors.toSet());
        List<ReportBlockReason> blockReasons = new ArrayList<>();
        if (!midMemberIds.equals(finalMemberIds)) {
            blockReasons.add(ReportBlockReason.PARTICIPANTS_MISMATCH);
        }
        if (midMemberIds.size() < 2 || finalMemberIds.size() < 2) {
            blockReasons.add(ReportBlockReason.TEAM_TOO_SMALL);
        }
        if (midParticipants.stream().anyMatch(member -> member.getSubmittedAt() == null)
                || finalParticipants.stream().anyMatch(member -> member.getSubmittedAt() == null)) {
            blockReasons.add(ReportBlockReason.PEER_EVALUATIONS_INCOMPLETE);
        }
        return new RoundAssessment(new RoundInputs(mid, finalRound, midMemberIds), List.copyOf(blockReasons));
    }

    private CalculationInputs prepareCalculation(Team team, ReportWeights weights, ClosedRounds closedRounds) {
        RoundAssessment roundAssessment = assessRounds(team, closedRounds);
        if (!roundAssessment.blockReasons().isEmpty()) {
            return CalculationInputs.blocked(roundAssessment.blockReasons());
        }
        RoundInputs rounds = roundAssessment.inputs();
        CompletedTasks completedTasks = loadCompletedTasks(team.getId(), rounds.finalRound(), rounds.memberIds());
        if (!completedTasks.valid()) {
            return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_UNCALCULABLE));
        }
        Map<UUID, BigInteger> workUnitsByUserId = zeroWorkUnitsByUserId(rounds.memberIds());
        for (CompletedTask task : completedTasks.tasks()) {
            for (Assignment assignment : task.assignments()) {
                BigInteger assignedWorkUnits = BigInteger.valueOf(task.weight())
                        .multiply(BigInteger.valueOf(assignment.allocationPercent()));
                workUnitsByUserId.computeIfPresent(assignment.userId(), (userId, total) -> total.add(assignedWorkUnits));
            }
        }
        PeerTotals midTotals = loadPeerTotals(rounds.mid().getId(), team.getId(), rounds.memberIds());
        if (!midTotals.complete()) {
            return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_INPUT_INCOMPLETE));
        }
        PeerTotals finalTotals = loadPeerTotals(rounds.finalRound().getId(), team.getId(), rounds.memberIds());
        if (!finalTotals.complete()) {
            return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_INPUT_INCOMPLETE));
        }
        Map<UUID, String> namesByUserId = userRepository.findAllById(rounds.memberIds()).stream()
                .collect(Collectors.toMap(User::getId, User::getName));
        if (namesByUserId.size() != rounds.memberIds().size()) {
            return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_INPUT_INCOMPLETE));
        }
        List<MemberInput> memberInputs = rounds.memberIds().stream().map(userId -> new MemberInput(userId,
                namesByUserId.get(userId), workUnitsByUserId.get(userId),
                midTotals.totalsByTargetId().get(userId), finalTotals.totalsByTargetId().get(userId))).toList();
        BigInteger totalWork = ReportSnapshot.totalCompletedWorkUnits(completedTasks.tasks());
        if (!reportCalculator.isCalculable(memberInputs, weights, totalWork)) {
            return CalculationInputs.blocked(List.of(ReportBlockReason.REPORT_UNCALCULABLE));
        }
        return new CalculationInputs(rounds, completedTasks.tasks(), memberInputs, totalWork, List.of());
    }

    private CompletedTasks loadCompletedTasks(Long teamId, EvaluationRound finalRound, Set<UUID> memberIds) {
        List<Task> tasks = taskRepository.findCompletedForReport(
                teamId, finalRound.reportCutoffAt(), finalRound.isLegacyReportCutoff());
        List<Long> taskIds = tasks.stream().map(Task::getId).toList();
        Map<Long, List<TaskAssignment>> assignmentsByTaskId = taskAssignmentRepository.findByTaskIdInOrderByIdAsc(taskIds).stream()
                .collect(Collectors.groupingBy(TaskAssignment::getTaskId));
        List<CompletedTask> completedTasks = new ArrayList<>();
        for (Task task : tasks) {
            List<TaskAssignment> taskAssignments = assignmentsByTaskId.getOrDefault(task.getId(), List.of());
            if (!hasValidReportAssignments(taskAssignments, memberIds)) {
                return new CompletedTasks(List.of(), false);
            }
            completedTasks.add(new CompletedTask(task.getId(), task.getCompletedAt(), task.getWeight(),
                    taskAssignments.stream().sorted(Comparator.comparing(assignment -> assignment.getUserId().toString()))
                            .map(assignment -> new Assignment(assignment.getUserId(), assignment.getAllocationPercent())).toList()));
        }
        return new CompletedTasks(List.copyOf(completedTasks), true);
    }

    private boolean hasValidReportAssignments(List<TaskAssignment> taskAssignments, Set<UUID> memberIds) {
        if (taskAssignments.isEmpty()) {
            return false;
        }
        int totalAllocationPercent = taskAssignments.stream().mapToInt(TaskAssignment::getAllocationPercent).sum();
        if (totalAllocationPercent != 100) {
            return false;
        }
        return taskAssignments.stream().noneMatch(assignment -> !memberIds.contains(assignment.getUserId())
                && assignment.getLeftTeamAt() == null);
    }

    private PeerTotals loadPeerTotals(Long roundId, Long teamId, Set<UUID> memberIds) {
        Map<UUID, CriteriaTotals> totalsByTargetId = memberIds.stream()
                .collect(Collectors.toMap(Function.identity(), ignored -> CriteriaTotals.zero()));
        Map<UUID, Integer> responseCountsByTargetId = new HashMap<>();
        for (var response : peerEvaluationRepository.findByRoundIdAndTargetTeamId(roundId, teamId)) {
            boolean hasInvalidEvaluator = !memberIds.contains(response.getEvaluatorId())
                    || response.getEvaluatorId().equals(response.getTargetId());
            if (hasInvalidEvaluator) {
                return new PeerTotals(Map.of(), false);
            }
            PeerScores scores = PeerScores.from(response.getScores());
            if (!scores.isValid()) {
                return new PeerTotals(Map.of(), false);
            }
            totalsByTargetId.compute(response.getTargetId(), (targetId, received) -> received.add(scores));
            responseCountsByTargetId.merge(response.getTargetId(), 1, Integer::sum);
        }
        int expectedResponseCount = memberIds.size() - 1;
        boolean hasIncompleteResponseCounts = memberIds.stream()
                .anyMatch(userId -> responseCountsByTargetId.getOrDefault(userId, 0) != expectedResponseCount);
        if (hasIncompleteResponseCounts) {
            return new PeerTotals(Map.of(), false);
        }
        return new PeerTotals(totalsByTargetId, true);
    }

    private Map<UUID, BigInteger> zeroWorkUnitsByUserId(Set<UUID> memberIds) {
        return memberIds.stream().collect(Collectors.toMap(Function.identity(), ignored -> BigInteger.ZERO));
    }
}
