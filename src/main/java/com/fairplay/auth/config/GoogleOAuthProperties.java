package com.fairplay.auth.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.google")
public record GoogleOAuthProperties(@NotBlank String clientId, @NotBlank String clientSecret,
                                     @NotBlank String redirectUri) {
    @Override
    public String toString() {
        return "GoogleOAuthProperties[redacted]";
    }
}
