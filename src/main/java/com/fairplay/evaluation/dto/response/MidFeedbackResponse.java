package com.fairplay.evaluation.dto.response;

import java.time.LocalDateTime;
import java.util.List;

public record MidFeedbackResponse(Long roundId, Long teamId, LocalDateTime asOf,
                                  LocalDateTime workSnapshotAt, List<MidFeedbackMember> members) {
}
