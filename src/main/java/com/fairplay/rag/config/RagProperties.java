package com.fairplay.rag.config;

import lombok.Getter;
import lombok.Setter;

import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("app.rag")
public class RagProperties {
    private boolean enabled;
    private String openaiApiKey = "";
    private String baseUrl = "https://api.openai.com/v1";

    public boolean isAvailable() {
        return enabled && openaiApiKey != null && !openaiApiKey.isBlank();
    }
}
