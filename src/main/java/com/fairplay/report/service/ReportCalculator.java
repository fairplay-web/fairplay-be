package com.fairplay.report.service;

import com.fairplay.report.dto.ReportWorkloadSummary;
import com.fairplay.report.entity.ReportSnapshot;
import com.fairplay.report.entity.ReportSnapshot.CriteriaAverages;
import com.fairplay.report.entity.ReportSnapshot.CriteriaTotals;
import com.fairplay.report.entity.ReportSnapshot.EvaluationDetails;
import com.fairplay.report.entity.ReportSnapshot.MemberResult;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.exception.ReportException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class ReportCalculator {
    public record MemberInput(UUID userId, String name, BigInteger completedWorkUnits,
                              CriteriaTotals midCriteriaTotals, CriteriaTotals finalCriteriaTotals) { }

    public boolean isCalculable(List<MemberInput> inputs, ReportWeights weights, BigInteger totalWork) {
        return inputs.size() >= 2 && (totalWork.signum() > 0 || weights.taskPercent() == 0);
    }

    public List<MemberResult> calculate(List<MemberInput> inputs, ReportWeights weights, BigInteger totalWork) {
        if (!isCalculable(inputs, weights, totalWork)) throw ReportException.uncalculable();
        int memberCount = inputs.size();
        return inputs.stream().sorted(Comparator.comparing(input -> input.userId().toString()))
                .map(input -> calculateMember(input, memberCount, totalWork, weights)).toList();
    }

    public ReportWorkloadSummary summarizeWorkload(ReportSnapshot snapshot) {
        BigInteger teamWorkUnits = ReportSnapshot.totalCompletedWorkUnits(snapshot.tasks());
        BigInteger memberCount = BigInteger.valueOf(snapshot.evaluatedMemberCount());
        BigInteger evaluatedWorkUnits = snapshot.members().stream().map(MemberResult::completedWorkUnits)
                .reduce(BigInteger.ZERO, BigInteger::add);
        BigDecimal equalShare = divide(BigInteger.valueOf(100), memberCount, 4);
        List<ReportWorkloadSummary.Member> members = snapshot.members().stream()
                .map(member -> new ReportWorkloadSummary.Member(member.userId(), member.name(),
                        workPercent(member.completedWorkUnits(), teamWorkUnits),
                        workPercent(member.completedWorkUnits().multiply(memberCount), teamWorkUnits))).toList();
        return new ReportWorkloadSummary(equalShare,
                workPercent(teamWorkUnits.subtract(evaluatedWorkUnits), teamWorkUnits), members);
    }

    private BigDecimal workPercent(BigInteger workUnits, BigInteger teamWorkUnits) {
        if (teamWorkUnits.signum() == 0) return null;
        return divide(workUnits.multiply(BigInteger.valueOf(100)), teamWorkUnits, 4);
    }

    private MemberResult calculateMember(MemberInput input, int memberCount, BigInteger totalWork, ReportWeights weights) {
        BigInteger evaluatorCount = BigInteger.valueOf(memberCount - 1L);
        BigInteger itemCount = evaluatorCount.multiply(BigInteger.valueOf(4));
        BigInteger peerMaximum = itemCount.multiply(BigInteger.valueOf(5));
        BigInteger workDenominator = totalWork.signum() == 0 ? BigInteger.ONE : totalWork;
        BigInteger cappedWork = input.completedWorkUnits().multiply(BigInteger.valueOf(memberCount)).min(totalWork);
        BigInteger taskNumerator = cappedWork.multiply(BigInteger.valueOf(weights.taskPercent()));
        BigInteger midNumerator = input.midCriteriaTotals().total().multiply(BigInteger.valueOf(weights.midPercent()));
        BigInteger finalNumerator = input.finalCriteriaTotals().total().multiply(BigInteger.valueOf(weights.finalPercent()));

        // 표시용 평균이나 반영점수를 다시 사용하지 않고 원본 분수의 가중합을 마지막에만 반올림한다.
        BigInteger totalNumerator = taskNumerator.multiply(peerMaximum)
                .add(midNumerator.add(finalNumerator).multiply(workDenominator));
        BigDecimal totalScore = divide(totalNumerator, workDenominator.multiply(peerMaximum), 1);
        EvaluationDetails details = new EvaluationDetails(
                totalWork.signum() == 0 ? null : divide(input.completedWorkUnits().multiply(BigInteger.valueOf(100)), totalWork, 4),
                totalWork.signum() == 0 ? null : divide(cappedWork.multiply(BigInteger.valueOf(100)), totalWork, 4),
                divide(input.midCriteriaTotals().total(), itemCount, 4), averages(input.midCriteriaTotals(), evaluatorCount),
                divide(input.midCriteriaTotals().total().multiply(BigInteger.valueOf(100)), peerMaximum, 4),
                divide(input.finalCriteriaTotals().total(), itemCount, 4), averages(input.finalCriteriaTotals(), evaluatorCount),
                divide(input.finalCriteriaTotals().total().multiply(BigInteger.valueOf(100)), peerMaximum, 4),
                divide(taskNumerator, workDenominator, 4), divide(midNumerator, peerMaximum, 4),
                divide(finalNumerator, peerMaximum, 4));
        return new MemberResult(input.userId(), input.name(), input.completedWorkUnits(), input.midCriteriaTotals(),
                input.finalCriteriaTotals(), totalScore, details);
    }

    private CriteriaAverages averages(CriteriaTotals totals, BigInteger evaluatorCount) {
        return new CriteriaAverages(divide(totals.taskExecution(), evaluatorCount, 4),
                divide(totals.responsibility(), evaluatorCount, 4), divide(totals.collaboration(), evaluatorCount, 4),
                divide(totals.communication(), evaluatorCount, 4));
    }

    private BigDecimal divide(BigInteger numerator, BigInteger denominator, int scale) {
        return new BigDecimal(numerator).divide(new BigDecimal(denominator), scale, RoundingMode.HALF_UP);
    }
}
