package com.fairplay.evaluation.service;

import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.task.exception.TaskException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class EvaluationWorkGuard {
    private final EvaluationRoundRepository evaluationRoundRepository;
    private final Clock clock;

    public LocalDateTime requireWorkOpen(Long teamId) {
        // DB의 마이크로초 단위에 맞춰 마감 직전 허용 시각이 마감 정각으로 반올림되지 않게 한다.
        LocalDateTime checkedAt = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
        if (isWorkClosed(teamId, checkedAt)) throw TaskException.workPeriodClosed();
        return checkedAt;
    }

    public boolean isWorkClosed(Long teamId) {
        return isWorkClosed(teamId, LocalDateTime.now(clock));
    }

    private boolean isWorkClosed(Long teamId, LocalDateTime asOf) {
        return evaluationRoundRepository.findOpensAtByTeamIdAndType(teamId, EvaluationRoundType.FINAL)
                .filter(opensAt -> !asOf.isBefore(opensAt)).isPresent();
    }
}
