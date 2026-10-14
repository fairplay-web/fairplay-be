package com.fairplay.evaluation.dto.response;

import java.time.OffsetDateTime;
import java.util.UUID;

public record PeerTargetResponse(UUID targetId, String name, Long teamId, boolean hasSavedResponse, OffsetDateTime submittedAt) { }
