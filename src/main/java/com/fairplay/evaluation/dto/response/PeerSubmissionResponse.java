package com.fairplay.evaluation.dto.response;

import java.time.LocalDateTime;

public record PeerSubmissionResponse(Long roundId, LocalDateTime submittedAt) { }
