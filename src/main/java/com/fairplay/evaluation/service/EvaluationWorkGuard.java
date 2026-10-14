package com.fairplay.evaluation.service;

import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.task.exception.TaskException;
import java.time.Clock;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class EvaluationWorkGuard {
    private final EvaluationRoundRepository evaluationRoundRepository;
    private final Clock clock;

    public void requireWorkOpen(Long teamId) {
        if (isWorkClosed(teamId)) throw TaskException.workPeriodClosed();
    }

    public boolean isWorkClosed(Long teamId) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        return evaluationRoundRepository.findClosesAtByTeamIdAndType(teamId, EvaluationRoundType.FINAL)
                .filter(closesAt -> !now.isBefore(closesAt)).isPresent();
    }
}
