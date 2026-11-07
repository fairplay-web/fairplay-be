package com.fairplay.evaluation.dto.response;

import java.util.List;
import java.util.UUID;

public record MidFeedbackMember(UUID userId, String name, int receivedEvaluationCount,
                                PeerScoreAverages averageScores, List<String> improvementGuidance,
                                MidFeedbackWorkSummary workSummary) {
}
