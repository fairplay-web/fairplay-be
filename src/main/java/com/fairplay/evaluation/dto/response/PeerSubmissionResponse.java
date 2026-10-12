package com.fairplay.evaluation.dto.response;

import java.time.OffsetDateTime;

public record PeerSubmissionResponse(Long roundId, OffsetDateTime submittedAt) { }
