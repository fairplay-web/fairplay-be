package com.fairplay.ai.config;

import com.fairplay.ai.client.EvaluationClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class AiEvaluationRuntimeConfig {
    @Bean
    ApplicationRunner requireEvaluationClient(AiEvaluationProperties properties, ObjectProvider<EvaluationClient> clients) {
        return arguments -> {
            if (properties.enabled() && clients.getIfAvailable() == null) {
                throw new IllegalStateException("AI 제공자 연동 전에는 app.ai.enabled=false로 유지해주세요.");
            }
        };
    }
    @Bean
    ThreadPoolTaskScheduler aiEvaluationScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ai-evaluation-");
        return scheduler;
    }
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("application-scheduler-");
        return scheduler;
    }
    @Bean
    ThreadPoolTaskExecutor aiEvaluationExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix("ai-call-");
        executor.setDaemon(true);
        return executor;
    }
}
