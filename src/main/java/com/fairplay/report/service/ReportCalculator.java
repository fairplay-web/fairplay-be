package com.fairplay.report.service;

import com.fairplay.report.entity.ReportSnapshot.ContributionDetails;
import com.fairplay.report.entity.ReportSnapshot.MemberResult;
import com.fairplay.report.entity.ReportWeights;
import com.fairplay.report.exception.ReportException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class ReportCalculator {
    public record MemberInput(UUID userId, String name, BigInteger completedWorkUnits,
                              BigInteger midScoreTotal, BigInteger finalScoreTotal) { }
    private record ExactResult(MemberInput input, BigInteger tenths, BigInteger remainder) { }
    private record Totals(BigInteger work, BigInteger mid, BigInteger finalRound) { }

    public boolean isCalculable(List<MemberInput> inputs, ReportWeights weights) {
        Totals totals = totals(inputs);
        return isComponentCalculable(totals.work(), weights.taskPercent())
                && isComponentCalculable(totals.mid(), weights.midPercent())
                && isComponentCalculable(totals.finalRound(), weights.finalPercent());
    }

    public List<MemberResult> calculate(List<MemberInput> inputs, ReportWeights weights) {
        Totals totals = totals(inputs);
        BigInteger totalWork = totals.work(), totalMid = totals.mid(), totalFinal = totals.finalRound();
        BigInteger workDenominator = denominator(totalWork, weights.taskPercent());
        BigInteger midDenominator = denominator(totalMid, weights.midPercent());
        BigInteger finalDenominator = denominator(totalFinal, weights.finalPercent());

        // 공통 분모를 사용해 중간 반올림 없이 0.1%p 단위와 나머지를 정확히 비교한다.
        BigInteger denominator = workDenominator.multiply(midDenominator).multiply(finalDenominator);
        List<ExactResult> exactResults = inputs.stream().map(input -> {
            BigInteger numerator = input.completedWorkUnits().multiply(midDenominator).multiply(finalDenominator)
                    .multiply(BigInteger.valueOf(weights.taskPercent()))
                    .add(input.midScoreTotal().multiply(workDenominator).multiply(finalDenominator)
                            .multiply(BigInteger.valueOf(weights.midPercent())))
                    .add(input.finalScoreTotal().multiply(workDenominator).multiply(midDenominator)
                            .multiply(BigInteger.valueOf(weights.finalPercent())));
            BigInteger[] division = numerator.multiply(BigInteger.TEN).divideAndRemainder(denominator);
            return new ExactResult(input, division[0], division[1]);
        }).toList();
        int remainingTenths = BigInteger.valueOf(1000).subtract(exactResults.stream()
                .map(ExactResult::tenths).reduce(BigInteger.ZERO, BigInteger::add)).intValueExact();
        Map<UUID, BigInteger> finalTenths = new HashMap<>();
        List<ExactResult> ranked = exactResults.stream().sorted(Comparator.comparing(ExactResult::remainder).reversed()
                .thenComparing(result -> result.input().userId().toString())).toList();
        for (int index = 0; index < ranked.size(); index++) {
            ExactResult result = ranked.get(index);
            finalTenths.put(result.input().userId(), result.tenths().add(index < remainingTenths ? BigInteger.ONE : BigInteger.ZERO));
        }
        return inputs.stream().sorted(Comparator.comparing(input -> input.userId().toString())).map(input -> {
            BigDecimal taskPart = percent(input.completedWorkUnits(), totalWork, weights.taskPercent());
            BigDecimal midPart = percent(input.midScoreTotal(), totalMid, weights.midPercent());
            BigDecimal finalPart = percent(input.finalScoreTotal(), totalFinal, weights.finalPercent());
            BigDecimal total = new BigDecimal(finalTenths.get(input.userId()), 1);
            ContributionDetails details = new ContributionDetails(percent(input.completedWorkUnits(), totalWork, 100),
                    percent(input.midScoreTotal(), totalMid, 100), percent(input.finalScoreTotal(), totalFinal, 100),
                    taskPart, midPart, finalPart, total.subtract(taskPart.add(midPart).add(finalPart)), total);
            return new MemberResult(input.userId(), input.name(), input.completedWorkUnits(), input.midScoreTotal(),
                    input.finalScoreTotal(), total, details);
        }).toList();
    }

    private BigDecimal percent(BigInteger value, BigInteger total, int weight) {
        if (total.signum() == 0) return BigDecimal.ZERO.setScale(4);
        return new BigDecimal(value.multiply(BigInteger.valueOf(weight))).divide(new BigDecimal(total), 4, RoundingMode.HALF_UP);
    }

    private BigInteger denominator(BigInteger total, int weight) {
        if (!isComponentCalculable(total, weight)) throw ReportException.uncalculable();
        return total.signum() == 0 ? BigInteger.ONE : total;
    }

    private boolean isComponentCalculable(BigInteger total, int weight) {
        return total.signum() != 0 || weight == 0;
    }

    private Totals totals(List<MemberInput> inputs) {
        return new Totals(
                inputs.stream().map(MemberInput::completedWorkUnits).reduce(BigInteger.ZERO, BigInteger::add),
                inputs.stream().map(MemberInput::midScoreTotal).reduce(BigInteger.ZERO, BigInteger::add),
                inputs.stream().map(MemberInput::finalScoreTotal).reduce(BigInteger.ZERO, BigInteger::add));
    }
}
