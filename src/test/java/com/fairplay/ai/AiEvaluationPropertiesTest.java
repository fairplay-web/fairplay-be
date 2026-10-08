package com.fairplay.ai;

import com.fairplay.ai.config.AiEvaluationProperties;
import java.time.Duration;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import com.fairplay.ai.config.AiEvaluationRuntimeConfig;
import static org.assertj.core.api.Assertions.*;

class AiEvaluationPropertiesTest {
    @Test @DisplayName("평가 비활성화 설정은 모델을 임의 선택하지 않으며 활성화에는 모델이 필요하다")
    void requiresExplicitModel() {
        var disabled = new AiEvaluationProperties(false, false, "", Set.of(), 1024, Duration.ofSeconds(1), Duration.ofSeconds(60));
        assertThat(disabled.model()).isEmpty();
        assertThatThrownBy(() -> new AiEvaluationProperties(true, false, "", Set.of(), 1024,
                Duration.ofSeconds(1), Duration.ofSeconds(60))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AiEvaluationProperties(true, false, "model", Set.of("exe"), 1024,
                Duration.ofSeconds(1), Duration.ofSeconds(60))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AiEvaluationProperties(true, false, "model", Set.of("pdf"), 1024,
                Duration.ofSeconds(60), Duration.ofSeconds(60))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test @DisplayName("제공자 미연동 상태에서 잘못 활성화하면 예약을 무기한 쌓기 전에 시작을 거부한다")
    void refusesEnabledRuntimeWithoutClient() {
        new ApplicationContextRunner().withUserConfiguration(AiEvaluationRuntimeConfig.class)
                .withBean(AiEvaluationProperties.class, () -> new AiEvaluationProperties(true, false, "model",
                        Set.of("pdf"), 1024, Duration.ofSeconds(1), Duration.ofSeconds(60)))
                .run(context -> assertThatThrownBy(() -> context.getBean(org.springframework.boot.ApplicationRunner.class).run(null))
                        .isInstanceOf(IllegalStateException.class).hasMessageContaining("제공자"));
    }
}
