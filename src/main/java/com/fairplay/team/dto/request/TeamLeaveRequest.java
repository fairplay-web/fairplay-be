package com.fairplay.team.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.List;
import java.util.UUID;

public record TeamLeaveRequest(UUID nextLeaderId, @NotNull List<@NotNull @Valid Handoff> handoffs) {
    public record Handoff(@NotNull @Positive Long taskId, @NotNull UUID recipientId,
                          @NotNull @PositiveOrZero Long expectedVersion) { }
}
