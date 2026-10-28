package com.fairplay.evaluation.service;

import com.fairplay.evaluation.repository.EvaluationRoundRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.function.LongConsumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class EvaluationRoundLifecycleWorker {
    private final EvaluationRoundRepository rounds;
    private final EvaluationRoundLifecycleService lifecycle;
    private final Clock clock;

    @Scheduled(fixedDelay = 30000)
    public void processScheduledRounds() {
        for (long roundId : rounds.findExpiredOpenIds(LocalDateTime.now(clock))) {
            processRound(roundId, lifecycle::closeExpiredRound);
        }
        // MID 마감 커밋 이후 FINAL 시작을 판단하며, 각 회차 실패는 다른 회차로 전파하지 않는다.
        for (long roundId : rounds.findDueDraftIds(LocalDateTime.now(clock))) {
            processRound(roundId, lifecycle::openDueRound);
        }
    }

    private void processRound(long roundId, LongConsumer transition) {
        try {
            transition.accept(roundId);
        } catch (RuntimeException exception) {
            log.error("평가 회차 자동 상태 변경 실패: roundId={}", roundId, exception);
        }
    }
}
