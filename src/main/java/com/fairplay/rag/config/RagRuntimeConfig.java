package com.fairplay.rag.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableConfigurationProperties(RagProperties.class)
public class RagRuntimeConfig {
    @Bean
    ThreadPoolTaskScheduler ragScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("rag-schedule-");
        return scheduler;
    }

    @Bean
    ThreadPoolTaskExecutor ragIndexExecutor() {
        return executor(1, "rag-index-");
    }

    @Bean
    ThreadPoolTaskExecutor ragQuestionExecutor() {
        return executor(2, "rag-question-");
    }

    private ThreadPoolTaskExecutor executor(int size, String prefix) {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(size);
        executor.setMaxPoolSize(size);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix(prefix);
        return executor;
    }
}
