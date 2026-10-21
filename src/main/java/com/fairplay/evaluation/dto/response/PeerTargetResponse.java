package com.fairplay.evaluation.dto.response;

import java.time.LocalDateTime;
import java.util.UUID;

public record PeerTargetResponse(UUID targetId, String name, Long teamId, boolean hasSavedResponse, LocalDateTime submittedAt) { }
