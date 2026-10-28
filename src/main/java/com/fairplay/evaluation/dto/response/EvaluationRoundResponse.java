package com.fairplay.evaluation.dto.response;

import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import java.time.LocalDateTime;
import java.util.List;

public record EvaluationRoundResponse(Long id, Long spaceId, EvaluationRoundType type, EvaluationRoundStatus status,
                                      Long version, LocalDateTime opensAt, LocalDateTime closesAt, int participantCount,
                                      SubmissionStatus mySubmissionStatus, LocalDateTime openedAt,
                                      List<EvaluationRoundStartBlockReason> startBlockReasons) {
    public enum SubmissionStatus { NOT_PARTICIPATING, NOT_SUBMITTED, SUBMITTED }
    public static EvaluationRoundResponse from(EvaluationRound round, int participantCount,
                                                SubmissionStatus submissionStatus, LocalDateTime asOf,
                                                List<EvaluationRoundStartBlockReason> startBlockReasons) {
        return new EvaluationRoundResponse(round.getId(), round.getSpaceId(), round.getType(), round.statusAt(asOf), round.getVersion(),
                round.getOpensAt(), round.getClosesAt(), participantCount, submissionStatus, round.getOpenedAt(), startBlockReasons);
    }
}
