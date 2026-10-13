package com.fairplay.ai.config;

import java.time.Duration;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties("app.ai-review")
public class AiReviewProperties {
    private boolean enabled;
    private String model = "gpt-6-luna";
    private Set<String> supportedExtensions = Set.of();
    private int maxDeliverables = 10;
    private long maxInputBytes = 10485760;
    private Duration requestTimeout = Duration.ofSeconds(60);
    private Duration executionTimeout = Duration.ofSeconds(180);
    private Duration newRunInterval = Duration.ofSeconds(60);
    private String openaiApiKey = "";
    private int maxOutputTokens = 8192;

    public void setSupportedExtensions(Set<String> extensions) {
        supportedExtensions = extensions.stream().filter(value -> !value.isBlank())
                .map(value -> value.strip().toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
    }

    public void validate() {
        Set<String> allowed = Set.of("txt", "md", "pdf", "doc", "docx", "ppt", "pptx", "xls", "xlsx");
        if (model == null || model.isBlank() || !allowed.containsAll(supportedExtensions)
                || maxDeliverables < 1 || maxInputBytes < 1 || maxOutputTokens < 1
                || requestTimeout == null || requestTimeout.isNegative() || requestTimeout.isZero()
                || executionTimeout == null || executionTimeout.compareTo(requestTimeout) < 0
                || newRunInterval == null || newRunInterval.isNegative() || newRunInterval.isZero()) {
            throw new IllegalStateException("AI 검토 모델·입력·시간 설정을 확인해주세요.");
        }
        if (enabled && (openaiApiKey == null || openaiApiKey.isBlank())) {
            throw new IllegalStateException("AI 검토 활성화에는 OPENAI_API_KEY 설정이 필요합니다.");
        }
    }
}
