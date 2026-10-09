package com.fairplay.ai.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.client.EvaluationClient;
import com.fairplay.ai.client.OpenAiEvaluationClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenAiEvaluationConfig {
    @Bean
    @ConditionalOnProperty(name = "app.ai.enabled", havingValue = "true")
    @ConditionalOnMissingBean(EvaluationClient.class)
    EvaluationClient openAiEvaluationClient(AiEvaluationProperties properties, ObjectMapper mapper,
            @Value("${app.ai.openai.api-key:}") String apiKey,
            @Value("${app.ai.openai.max-output-tokens:8192}") int maxOutputTokens) {
        return new OpenAiEvaluationClient(properties, mapper, apiKey, maxOutputTokens);
    }
}
