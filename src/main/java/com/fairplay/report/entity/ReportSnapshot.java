package com.fairplay.report.entity;

import com.fairplay.evaluation.dto.PeerScores;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record ReportSnapshot(LocalDateTime cutoffAt, Long midRoundId, Long finalRoundId,
                             int evaluatedMemberCount, List<CompletedTask> tasks, List<MemberResult> members,
                             ReportWeights weights) {
    public ReportSnapshot {
        tasks = List.copyOf(tasks);
        members = List.copyOf(members);
    }

    public static BigInteger totalCompletedWorkUnits(List<CompletedTask> tasks) {
        return tasks.stream().map(task -> BigInteger.valueOf(task.weight()).multiply(BigInteger.valueOf(100)))
                .reduce(BigInteger.ZERO, BigInteger::add);
    }

    public record CompletedTask(Long taskId, LocalDateTime completedAt, int weight, List<Assignment> assignments) {
        public CompletedTask { assignments = List.copyOf(assignments); }
    }

    public record Assignment(UUID userId, int allocationPercent) { }

    public record CriteriaTotals(BigInteger taskExecution, BigInteger responsibility,
                                 BigInteger collaboration, BigInteger communication) {
        public static CriteriaTotals zero() {
            return new CriteriaTotals(BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO, BigInteger.ZERO);
        }

        public CriteriaTotals add(PeerScores scores) {
            return new CriteriaTotals(taskExecution.add(BigInteger.valueOf(scores.taskExecution())),
                    responsibility.add(BigInteger.valueOf(scores.responsibility())),
                    collaboration.add(BigInteger.valueOf(scores.collaboration())),
                    communication.add(BigInteger.valueOf(scores.communication())));
        }

        public BigInteger total() { return taskExecution.add(responsibility).add(collaboration).add(communication); }
    }

    public record CriteriaAverages(BigDecimal taskExecution, BigDecimal responsibility,
                                   BigDecimal collaboration, BigDecimal communication) { }

    public record MemberResult(UUID userId, String name, BigInteger completedWorkUnits,
                               CriteriaTotals midCriteriaTotals, CriteriaTotals finalCriteriaTotals,
                               BigDecimal totalScore, EvaluationDetails details) { }

    public record EvaluationDetails(BigDecimal taskRatioPercent, BigDecimal taskScore,
                                    BigDecimal midEvaluationAverage, CriteriaAverages midCriteriaAverages,
                                    BigDecimal midEvaluationScore, BigDecimal finalEvaluationAverage,
                                    CriteriaAverages finalCriteriaAverages, BigDecimal finalEvaluationScore,
                                    BigDecimal taskWeightedScore, BigDecimal midWeightedScore,
                                    BigDecimal finalWeightedScore) { }
}
