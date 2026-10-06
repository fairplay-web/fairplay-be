package com.fairplay.ai.config;

import java.time.Duration;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public record AiEvaluationProperties(
        @Value("${app.ai.enabled:false}") boolean enabled,
        @Value("${app.ai.scheduling-enabled:true}") boolean schedulingEnabled,
        @Value("${app.ai.model:}") String model,
        @Value("${app.ai.supported-extensions:}") Set<String> supportedExtensions,
        @Value("${app.ai.max-input-bytes:10485760}") long maxInputBytes,
        @Value("${app.ai.request-timeout:60s}") Duration requestTimeout,
        @Value("${app.ai.lease-duration:180s}") Duration leaseDuration) {
    public static final String PROMPT_VERSION = "task-quality-v1";
    public static final String RUBRIC_VERSION = "task-quality-v1";
    public static final Set<String> TARGET_EXTENSIONS = Set.of("txt", "md", "pdf", "hwp", "hwpx", "ppt", "pptx", "xls", "xlsx");
    public AiEvaluationProperties {
        supportedExtensions = supportedExtensions == null ? Set.of() : Set.copyOf(supportedExtensions);
        if (maxInputBytes < 1 || maxInputBytes > 104857600 || requestTimeout.isNegative() || requestTimeout.isZero()
                || leaseDuration.compareTo(requestTimeout.plusSeconds(30)) <= 0
                || !TARGET_EXTENSIONS.containsAll(supportedExtensions)) {
            throw new IllegalArgumentException("AI 입력 한도·시간 제한·지원 형식을 확인해주세요.");
        }
        if (enabled && model.isBlank()) {
            throw new IllegalArgumentException("AI 활성화에는 실제 모델 식별자가 필요합니다.");
        }
    }
    @Override public String toString() { return "AiEvaluationProperties[enabled=" + enabled + "]"; }
}
