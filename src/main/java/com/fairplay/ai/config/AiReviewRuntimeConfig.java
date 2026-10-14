package com.fairplay.ai.config;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableConfigurationProperties(AiReviewProperties.class)
public class AiReviewRuntimeConfig {
    @Bean
    ApplicationRunner validateAiReviewSettings(AiReviewProperties properties) { return arguments -> properties.validate(); }

    @Bean
    ThreadPoolTaskScheduler aiReviewScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("ai-review-schedule-");
        return scheduler;
    }

    @Bean
    ThreadPoolTaskExecutor aiReviewExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix("ai-review-call-");
        return executor;
    }
}
