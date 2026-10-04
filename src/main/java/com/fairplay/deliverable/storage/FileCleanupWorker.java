package com.fairplay.deliverable.storage;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Slf4j
@Configuration
@EnableScheduling
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.deliverables.cleanup-enabled", havingValue = "true", matchIfMissing = true)
public class FileCleanupWorker {
    private final FileCleanupService fileCleanupService;
    @Scheduled(initialDelay = 5000, fixedDelay = 60000)
    public void processScheduledFileCleanupJobs() {
        try { fileCleanupService.processDueFileCleanupJobs(); }
        catch (RuntimeException exception) { log.warn("산출물 정리 큐 처리 실패; 다음 주기에 재시도합니다."); }
    }
}
