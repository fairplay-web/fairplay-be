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
import com.fairplay.report.entity.ReportSnapshot;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.entity.ReportSnapshot.CompletedTask;
import com.fairplay.report.entity.ReportSnapshot.Assignment;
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
import java.util.Optional;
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
    private final EvaluationRoundRepository roundRepository;
    private final EvaluationRoundParticipantRepository participantRepository;
    private final PeerEvaluationRepository peerEvaluationRepository;
    private final TaskRepository taskRepository;
    private final TaskAssignmentRepository assignmentRepository;
    private final UserRepository userRepository;
    private final ReportCalculator calculator;

    private record RoundInputs(EvaluationRound mid, EvaluationRound finalRound, Set<UUID> memberIds) { }
    private record RoundAssessment(RoundInputs inputs, List<ReportBlockReason> blockReasons) { }

    public ReportSnapshot calculateSnapshot(Team team, ReportWeights weights) {
        RoundAssessment assessment = assessRounds(team);
        if (assessment.blockReasons().stream().anyMatch(reason -> reason != ReportBlockReason.TEAM_TOO_SMALL)) {
            throw ReportException.inputIncomplete();
        }
        if (!assessment.blockReasons().isEmpty()) throw ReportException.teamTooSmall();
        return calculateSnapshot(team.getId(), assessment.inputs(), weights);
    }

    public void requirePublicationReady(Team team) {
        if (!publicationBlockReasons(team).isEmpty()) throw ReportException.publicationBlocked();
    }

    public List<ReportBlockReason> publicationBlockReasons(Team team) {
        return assessRounds(team).blockReasons();
    }

    public List<ReportBlockReason> generationBlockReasons(Team team, ReportWeights weights) {
        RoundAssessment assessment = assessRounds(team);
        if (!assessment.blockReasons().isEmpty()) return assessment.blockReasons();
        try {
            calculateSnapshot(team.getId(), assessment.inputs(), weights);
            return List.of();
        } catch (ReportException exception) {
            return switch (exception.getCode()) {
                case "REPORT_INPUT_INCOMPLETE" -> List.of(ReportBlockReason.REPORT_INPUT_INCOMPLETE);
                case "REPORT_UNCALCULABLE" -> List.of(ReportBlockReason.REPORT_UNCALCULABLE);
                default -> throw exception;
            };
        }
    }

    private RoundAssessment assessRounds(Team team) {
        Optional<EvaluationRound> mid = roundRepository.findBySpaceIdAndTypeAndStatus(
                team.getSpaceId(), EvaluationRoundType.MID, EvaluationRoundStatus.CLOSED);
        Optional<EvaluationRound> finalRound = roundRepository.findBySpaceIdAndTypeAndStatus(
                team.getSpaceId(), EvaluationRoundType.FINAL, EvaluationRoundStatus.CLOSED);
        if (mid.isEmpty() || finalRound.isEmpty()) {
            return new RoundAssessment(null, List.of(ReportBlockReason.ROUNDS_NOT_CLOSED));
        }
        List<EvaluationRoundParticipant> midMembers = participantRepository.findByRoundIdAndTeamIdOrderByUserIdAsc(mid.get().getId(), team.getId());
        List<EvaluationRoundParticipant> finalMembers = participantRepository.findByRoundIdAndTeamIdOrderByUserIdAsc(finalRound.get().getId(), team.getId());
        Set<UUID> memberIds = midMembers.stream().map(EvaluationRoundParticipant::getUserId).collect(Collectors.toSet());
        Set<UUID> finalIds = finalMembers.stream().map(EvaluationRoundParticipant::getUserId).collect(Collectors.toSet());
        List<ReportBlockReason> reasons = new ArrayList<>();
        if (!memberIds.equals(finalIds)) reasons.add(ReportBlockReason.PARTICIPANTS_MISMATCH);
        if (memberIds.size() < 2 || finalIds.size() < 2) reasons.add(ReportBlockReason.TEAM_TOO_SMALL);
        if (midMembers.stream().anyMatch(member -> member.getSubmittedAt() == null)
                || finalMembers.stream().anyMatch(member -> member.getSubmittedAt() == null)) {
            reasons.add(ReportBlockReason.PEER_EVALUATIONS_INCOMPLETE);
        }
        return new RoundAssessment(new RoundInputs(mid.get(), finalRound.get(), memberIds), List.copyOf(reasons));
    }

    private ReportSnapshot calculateSnapshot(Long teamId, RoundInputs rounds, ReportWeights weights) {
        List<CompletedTask> tasks = completedTasks(teamId, rounds.finalRound().getClosesAt(), rounds.memberIds());
        Map<UUID, BigInteger> workTotals = zeroTotals(rounds.memberIds());
        for (CompletedTask task : tasks) {
            for (Assignment assignment : task.assignments()) {
                BigInteger units = BigInteger.valueOf(task.weight()).multiply(BigInteger.valueOf(assignment.allocationPercent()));
                workTotals.merge(assignment.userId(), units, BigInteger::add);
            }
        }
        Map<UUID, BigInteger> midTotals = peerTotals(rounds.mid().getId(), teamId, rounds.memberIds());
        Map<UUID, BigInteger> finalTotals = peerTotals(rounds.finalRound().getId(), teamId, rounds.memberIds());
        Map<UUID, String> names = userRepository.findAllById(rounds.memberIds()).stream().collect(Collectors.toMap(User::getId, User::getName));
        if (names.size() != rounds.memberIds().size()) throw ReportException.inputIncomplete();
        List<MemberInput> inputs = rounds.memberIds().stream().map(userId -> new MemberInput(userId, names.get(userId),
                workTotals.get(userId), midTotals.get(userId), finalTotals.get(userId))).toList();
        return new ReportSnapshot(rounds.finalRound().getClosesAt(), rounds.mid().getId(), rounds.finalRound().getId(), tasks,
                calculator.calculate(inputs, weights), weights);
    }

    private List<CompletedTask> completedTasks(Long teamId, LocalDateTime cutoffAt, Set<UUID> memberIds) {
        List<Task> tasks = taskRepository.findCompletedForReport(teamId, cutoffAt);
        List<Long> taskIds = tasks.stream().map(Task::getId).toList();
        Map<Long, List<TaskAssignment>> assignments = assignmentRepository.findByTaskIdInOrderByIdAsc(taskIds).stream()
                .collect(Collectors.groupingBy(TaskAssignment::getTaskId));
        return tasks.stream().map(task -> {
            List<TaskAssignment> taskAssignments = assignments.getOrDefault(task.getId(), List.of());
            if (taskAssignments.isEmpty() || taskAssignments.stream().mapToInt(TaskAssignment::getAllocationPercent).sum() != 100
                    || taskAssignments.stream().anyMatch(assignment -> !memberIds.contains(assignment.getUserId()))) throw ReportException.uncalculable();
            return new CompletedTask(task.getId(), task.getCompletedAt(), task.getWeight(),
                    taskAssignments.stream().sorted(Comparator.comparing(assignment -> assignment.getUserId().toString()))
                            .map(assignment -> new Assignment(assignment.getUserId(), assignment.getAllocationPercent())).toList());
        }).toList();
    }

    private Map<UUID, BigInteger> peerTotals(Long roundId, Long teamId, Set<UUID> memberIds) {
        Map<UUID, BigInteger> totals = zeroTotals(memberIds);
        Map<UUID, Integer> responseCounts = new HashMap<>();
        for (var response : peerEvaluationRepository.findByRoundIdAndTargetTeamId(roundId, teamId)) {
            if (!memberIds.contains(response.getEvaluatorId()) || response.getEvaluatorId().equals(response.getTargetId())) throw ReportException.inputIncomplete();
            PeerScores scores = PeerScores.from(response.getScores());
            if (!scores.isValid()) throw ReportException.inputIncomplete();
            int sum = scores.taskExecution() + scores.responsibility() + scores.collaboration() + scores.communication();
            totals.merge(response.getTargetId(), BigInteger.valueOf(sum), BigInteger::add);
            responseCounts.merge(response.getTargetId(), 1, Integer::sum);
        }
        if (memberIds.stream().anyMatch(userId -> responseCounts.getOrDefault(userId, 0) != memberIds.size() - 1)) throw ReportException.inputIncomplete();
        // 모두 같은 수의 평가를 받으므로 수신 평균의 공통 분모 4*(N-1)는 정규화 시 상쇄된다.
        return totals;
    }

    private Map<UUID, BigInteger> zeroTotals(Set<UUID> memberIds) {
        return memberIds.stream().collect(Collectors.toMap(Function.identity(), ignored -> BigInteger.ZERO));
    }

}
