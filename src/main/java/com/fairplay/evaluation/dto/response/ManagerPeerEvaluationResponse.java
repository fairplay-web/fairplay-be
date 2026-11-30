package com.fairplay.evaluation.dto.response;

import com.fairplay.evaluation.dto.PeerScores;
import com.fairplay.evaluation.entity.EvaluationRoundType;
import com.fairplay.evaluation.entity.PeerEvaluation;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public record ManagerPeerEvaluationResponse(Long roundId, EvaluationRoundType type, Long teamId,
                                            int requiredCount, int submittedCount, int missingCount,
                                            List<Response> responses) {
    public record Response(UUID evaluatorId, String evaluatorName, UUID targetId, String targetName,
                           PeerScores scores, String reason, LocalDateTime submittedAt) {
        public static Response from(PeerEvaluation evaluation, String evaluatorName, String targetName,
                LocalDateTime submittedAt) {
            return new Response(evaluation.getEvaluatorId(), evaluatorName, evaluation.getTargetId(), targetName,
                    PeerScores.from(evaluation.getScores()), evaluation.getReason(), submittedAt);
        }
    }
}
