package com.fairplay.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fairplay.ai.client.EvaluationClient;
import com.fairplay.ai.config.AiEvaluationProperties;
import com.fairplay.ai.config.OpenAiEvaluationConfig;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;

class OpenAiActivationContractTest {
    private ApplicationContextRunner context(boolean enabled, Set<String> extensions) {
        return new ApplicationContextRunner().withUserConfiguration(OpenAiEvaluationConfig.class)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(AiEvaluationProperties.class, () -> new AiEvaluationProperties(enabled, false,
                        "gpt-6-luna", extensions, 10485760, Duration.ofSeconds(60), Duration.ofSeconds(180)))
                .withPropertyValues("app.ai.enabled=" + enabled);
    }

    @Test @DisplayName("비활성화에서는 키 없이 시작하고 외부 평가를 실행할 클라이언트를 만들지 않는다")
    void startsDisabledWithoutCredentials() {
        context(false, Set.of()).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(EvaluationClient.class);
        });
    }

    @Test @DisplayName("활성화에는 API 키가 필요하며 미지원 형식을 평가 가능으로 설정할 수 없다")
    void refusesInvalidActivation() {
        context(true, Set.of()).run(context -> assertThat(context).hasFailed());
        for (String unsupportedExtension : Set.of("hwp", "hwpx")) {
            context(true, Set.of(unsupportedExtension)).withPropertyValues("app.ai.openai.api-key=test-private-key")
                    .run(context -> assertThat(context).hasFailed());
        }
        context(true, Set.of("pdf", "doc", "docx")).withPropertyValues("app.ai.openai.api-key=test-private-key")
                .run(context -> assertThat(context).hasNotFailed().hasSingleBean(EvaluationClient.class));
    }
}
