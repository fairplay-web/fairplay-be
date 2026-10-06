package com.fairplay.team.dto.request;

import jakarta.validation.constraints.NotNull;

public record TeamDeletionConsentRequest(@NotNull Boolean agree) { }
