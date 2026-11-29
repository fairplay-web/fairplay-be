package com.fairplay.deliverable.storage;

import com.fairplay.deliverable.exception.DeliverableException;
import com.fairplay.deliverable.repository.FileCleanupRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class FileCleanupService {
    private final FileCleanupRepository fileCleanupRepository;
    private final Clock clock;
    private final LocalFileStore localFileStore;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reservePreparedFileCleanup(String fileKey) {
        fileCleanupRepository.reserve(fileKey, LocalDateTime.now(clock).plusHours(1));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void claimPreparedFile(String fileKey) {
        if (!fileCleanupRepository.acquireCleanupJobLock(fileKey) || !localFileStore.exists(fileKey)) {
            throw DeliverableException.storageFailure();
        }
        fileCleanupRepository.delete(fileKey);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueFileCleanup(String fileKey) {
        if (fileKey == null) return;
        fileCleanupRepository.enqueueIfAbsent(fileKey, LocalDateTime.now(clock));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void schedulePreparedFileCleanupNow(String fileKey) {
        fileCleanupRepository.reschedule(fileKey, LocalDateTime.now(clock));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void processDueFileCleanupJobs() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<String> dueFileKeys = fileCleanupRepository.acquireDueCleanupJobLocks(now);
        for (String fileKey : dueFileKeys) processFileCleanupJob(fileKey, now);
    }

    private void processFileCleanupJob(String fileKey, LocalDateTime now) {
        // 정상 참조가 있는 원본은 정리하지 않는다.
        if (fileCleanupRepository.isReferencedByCurrentFile(fileKey)) {
            fileCleanupRepository.delete(fileKey);
            return;
        }
        try {
            localFileStore.delete(fileKey);
            fileCleanupRepository.delete(fileKey);
        } catch (RuntimeException exception) {
            fileCleanupRepository.recordFailureAndReschedule(fileKey, now.plusMinutes(1));
            log.warn("산출물 파일 정리 실패; 다음 주기에 재시도합니다.");
        }
    }
}
