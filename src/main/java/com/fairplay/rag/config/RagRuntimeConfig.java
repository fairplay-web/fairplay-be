package com.fairplay.rag.config;

import static com.fairplay.rag.service.RagRequestLimiter.MAX_CONCURRENT_QUESTIONS;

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
    ThreadPoolTaskScheduler ragIndexTimeoutScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("rag-index-timeout-");
        return scheduler;
    }

    @Bean
    ThreadPoolTaskExecutor ragIndexExecutor() {
        return createExecutor(1, "rag-index-");
    }

    @Bean
    ThreadPoolTaskExecutor ragQuestionExecutor() {
        return createExecutor(MAX_CONCURRENT_QUESTIONS, "rag-question-");
    }

    private ThreadPoolTaskExecutor createExecutor(int concurrency, String threadNamePrefix) {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(concurrency);
        executor.setMaxPoolSize(concurrency);
        executor.setQueueCapacity(0);
        executor.setThreadNamePrefix(threadNamePrefix);
        return executor;
    }
}
