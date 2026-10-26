package com.fairplay.rag.config;

import lombok.Getter;
import lombok.Setter;

import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("app.rag")
public class RagProperties {
    private boolean enabled;
    private SearchStrategy searchStrategy = SearchStrategy.KEYWORD_FIRST;
    private String openaiApiKey = "";
    private String baseUrl = "https://api.openai.com/v1";

    public enum SearchStrategy {
        KEYWORD_FIRST,
        KEYWORD_ONLY
    }

    public boolean isAvailable() {
        return enabled && openaiApiKey != null && !openaiApiKey.isBlank();
    }
}
