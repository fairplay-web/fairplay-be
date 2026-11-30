package com.fairplay.evaluation.dto.response;

import com.fairplay.evaluation.entity.EvaluationRoundParticipant;
import java.time.LocalDateTime;
import java.util.UUID;

public record PeerTargetResponse(UUID targetId, String name, Long teamId, boolean hasSavedResponse, LocalDateTime submittedAt) {
    public static PeerTargetResponse from(EvaluationRoundParticipant participant, String name,
            boolean hasSavedResponse, LocalDateTime submittedAt) {
        return new PeerTargetResponse(participant.getUserId(), name, participant.getTeamId(), hasSavedResponse, submittedAt);
    }
}
