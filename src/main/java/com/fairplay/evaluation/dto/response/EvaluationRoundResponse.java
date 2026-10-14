package com.fairplay.evaluation.dto.response;

import com.fairplay.evaluation.entity.EvaluationRound;
import com.fairplay.evaluation.entity.EvaluationRoundStatus;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import java.time.OffsetDateTime;

public record EvaluationRoundResponse(Long id, Long spaceId, EvaluationRoundType type, EvaluationRoundStatus status,
                                      Long version, OffsetDateTime opensAt, OffsetDateTime closesAt, int participantCount,
                                      SubmissionStatus mySubmissionStatus) {
    public enum SubmissionStatus { NOT_PARTICIPATING, NOT_SUBMITTED, SUBMITTED }
    public static EvaluationRoundResponse from(EvaluationRound round, int participantCount,
                                                SubmissionStatus submissionStatus, OffsetDateTime asOf) {
        return new EvaluationRoundResponse(round.getId(), round.getSpaceId(), round.getType(), round.statusAt(asOf), round.getVersion(),
                round.getOpensAt(), round.getClosesAt(), participantCount, submissionStatus);
    }
}
