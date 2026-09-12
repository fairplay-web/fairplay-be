package com.fairplay.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record GoogleLoginRequest(@NotBlank @Size(max = 4096) String code) {
    @Override
    public String toString() {
        return "GoogleLoginRequest[redacted]";
    }
}
