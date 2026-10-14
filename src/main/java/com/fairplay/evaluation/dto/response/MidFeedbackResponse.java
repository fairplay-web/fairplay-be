package com.fairplay.evaluation.dto.response;

import java.time.OffsetDateTime;
import java.util.List;

public record MidFeedbackResponse(Long roundId, Long teamId, OffsetDateTime asOf, List<MidFeedbackMember> members) {
}
