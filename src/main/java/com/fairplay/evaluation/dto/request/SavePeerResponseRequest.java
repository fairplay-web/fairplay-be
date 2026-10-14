package com.fairplay.evaluation.dto.request;

import com.fairplay.evaluation.dto.PeerScores;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

public record SavePeerResponseRequest(@NotNull @Valid PeerScores scores, String reason) { }
