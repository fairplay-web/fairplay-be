package com.fairplay.report.service;

import com.fairplay.report.entity.ReportSnapshot.ContributionDetails;
import com.fairplay.report.entity.ReportSnapshot.MemberResult;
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

    public List<MemberResult> calculate(List<MemberInput> inputs) {
        BigInteger totalWork = inputs.stream().map(MemberInput::completedWorkUnits).reduce(BigInteger.ZERO, BigInteger::add);
        BigInteger totalMid = inputs.stream().map(MemberInput::midScoreTotal).reduce(BigInteger.ZERO, BigInteger::add);
        BigInteger totalFinal = inputs.stream().map(MemberInput::finalScoreTotal).reduce(BigInteger.ZERO, BigInteger::add);
        if (totalWork.signum() == 0 || totalMid.signum() == 0 || totalFinal.signum() == 0) throw ReportException.uncalculable();

        // 공통 분모를 사용해 중간 반올림 없이 0.1%p 단위와 나머지를 정확히 비교한다.
        BigInteger denominator = totalWork.multiply(totalMid).multiply(totalFinal);
        List<ExactResult> exactResults = inputs.stream().map(input -> {
            BigInteger numerator = input.completedWorkUnits().multiply(totalMid).multiply(totalFinal).multiply(BigInteger.valueOf(70))
                    .add(input.midScoreTotal().multiply(totalWork).multiply(totalFinal).multiply(BigInteger.TEN))
                    .add(input.finalScoreTotal().multiply(totalWork).multiply(totalMid).multiply(BigInteger.valueOf(20)));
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
            BigDecimal taskPart = percent(input.completedWorkUnits(), totalWork, 70);
            BigDecimal midPart = percent(input.midScoreTotal(), totalMid, 10);
            BigDecimal finalPart = percent(input.finalScoreTotal(), totalFinal, 20);
            BigDecimal total = new BigDecimal(finalTenths.get(input.userId()), 1);
            ContributionDetails details = new ContributionDetails(percent(input.completedWorkUnits(), totalWork, 100),
                    percent(input.midScoreTotal(), totalMid, 100), percent(input.finalScoreTotal(), totalFinal, 100),
                    taskPart, midPart, finalPart, total.subtract(taskPart.add(midPart).add(finalPart)), total);
            return new MemberResult(input.userId(), input.name(), input.completedWorkUnits(), input.midScoreTotal(),
                    input.finalScoreTotal(), total, details);
        }).toList();
    }

    private BigDecimal percent(BigInteger value, BigInteger total, int weight) {
        return new BigDecimal(value.multiply(BigInteger.valueOf(weight))).divide(new BigDecimal(total), 4, RoundingMode.HALF_UP);
    }
}
