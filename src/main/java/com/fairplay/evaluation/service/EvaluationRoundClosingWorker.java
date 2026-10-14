package com.fairplay.evaluation.service;

import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import java.time.Clock;
import java.time.OffsetDateTime;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class EvaluationRoundClosingWorker {
    private final EvaluationRoundRepository roundRepository;
    private final Clock clock;

    @Scheduled(fixedDelay = 30000)
    @Transactional
    public void closeExpiredRounds() {
        for (EvaluationRound candidate : roundRepository.findByStatusAndClosesAtLessThanEqual(
                EvaluationRoundStatus.OPEN, OffsetDateTime.now(clock))) {
            EvaluationRound round = roundRepository.findByIdForUpdate(candidate.getId()).orElse(null);
            if (round != null) round.closeIfExpired(OffsetDateTime.now(clock));
        }
    }
}
