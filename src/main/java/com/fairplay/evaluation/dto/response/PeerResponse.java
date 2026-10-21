package com.fairplay.evaluation.dto.response;

import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.entity.PeerEvaluation;
import java.time.LocalDateTime;
import java.util.UUID;

public record PeerResponse(Long roundId, UUID targetId, PeerScores scores, String reason,
                           LocalDateTime updatedAt, LocalDateTime submittedAt) {
    public static PeerResponse from(PeerEvaluation evaluation, LocalDateTime submittedAt) {
        return new PeerResponse(evaluation.getRoundId(), evaluation.getTargetId(), PeerScores.from(evaluation.getScores()),
                evaluation.getReason(), evaluation.getUpdatedAt(), submittedAt);
    }
}
