package com.fairplay.deliverable.storage;

import com.fairplay.deliverable.exception.DeliverableException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@RequiredArgsConstructor
public class FileCleanupService {
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final LocalFileStore localFileStore;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reservePreparedFileCleanup(String fileKey) {
        jdbcTemplate.update("INSERT INTO file_cleanup_jobs(file_key, not_before) VALUES (?, ?)",
                fileKey, LocalDateTime.now(clock).plusHours(1));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void claimPreparedFile(String fileKey) {
        List<String> reservedFileKeys = jdbcTemplate.queryForList("SELECT file_key FROM file_cleanup_jobs WHERE file_key=? FOR UPDATE", String.class, fileKey);
        if (reservedFileKeys.isEmpty() || !localFileStore.exists(fileKey)) throw DeliverableException.storageFailure();
        deleteCleanupJob(fileKey);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueueFileCleanup(String fileKey) {
        if (fileKey == null) return;
        jdbcTemplate.update("INSERT INTO file_cleanup_jobs(file_key,not_before) VALUES (?,?) ON CONFLICT(file_key) DO NOTHING",
                fileKey, LocalDateTime.now(clock));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void schedulePreparedFileCleanupNow(String fileKey) {
        jdbcTemplate.update("UPDATE file_cleanup_jobs SET not_before=? WHERE file_key=?", LocalDateTime.now(clock), fileKey);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void processDueFileCleanupJobs() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<String> dueFileKeys = jdbcTemplate.queryForList("""
                SELECT file_key FROM file_cleanup_jobs WHERE not_before <= ?
                ORDER BY not_before, file_key LIMIT 100 FOR UPDATE SKIP LOCKED
                """, String.class, now);
        for (String fileKey : dueFileKeys) processFileCleanupJob(fileKey, now);
    }

    private void processFileCleanupJob(String fileKey, LocalDateTime now) {
        // 정상 참조가 있는 원본은 정리하지 않는다.
        if (isReferencedByCurrentFile(fileKey)) {
            deleteCleanupJob(fileKey);
            return;
        }
        try {
            localFileStore.delete(fileKey);
            deleteCleanupJob(fileKey);
        } catch (RuntimeException exception) {
            jdbcTemplate.update("UPDATE file_cleanup_jobs SET attempts=attempts+1,not_before=? WHERE file_key=?", now.plusMinutes(1), fileKey);
            log.warn("산출물 파일 정리 실패; 다음 주기에 재시도합니다.");
        }
    }

    private boolean isReferencedByCurrentFile(String fileKey) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM deliverables WHERE file_key=?) "
                        + "OR EXISTS(SELECT 1 FROM announcement_attachments WHERE file_key=?)", Boolean.class, fileKey, fileKey));
    }

    private void deleteCleanupJob(String fileKey) {
        jdbcTemplate.update("DELETE FROM file_cleanup_jobs WHERE file_key=?", fileKey);
    }
}
