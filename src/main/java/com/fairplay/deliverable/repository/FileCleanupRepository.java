package com.fairplay.deliverable.repository;

import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class FileCleanupRepository {
    private final JdbcTemplate jdbcTemplate;

    public void reserve(String fileKey, LocalDateTime notBefore) {
        jdbcTemplate.update("INSERT INTO file_cleanup_jobs(file_key, not_before) VALUES (?, ?)",
                fileKey, notBefore);
    }

    public boolean acquireCleanupJobLock(String fileKey) {
        return !jdbcTemplate.queryForList(
                "SELECT file_key FROM file_cleanup_jobs WHERE file_key=? FOR UPDATE", String.class, fileKey).isEmpty();
    }

    public void enqueueIfAbsent(String fileKey, LocalDateTime notBefore) {
        jdbcTemplate.update("INSERT INTO file_cleanup_jobs(file_key,not_before) VALUES (?,?) ON CONFLICT(file_key) DO NOTHING",
                fileKey, notBefore);
    }

    public void reschedule(String fileKey, LocalDateTime notBefore) {
        jdbcTemplate.update("UPDATE file_cleanup_jobs SET not_before=? WHERE file_key=?", notBefore, fileKey);
    }

    public List<String> acquireDueCleanupJobLocks(LocalDateTime asOf) {
        return jdbcTemplate.queryForList("""
                SELECT file_key FROM file_cleanup_jobs WHERE not_before <= ?
                ORDER BY not_before, file_key LIMIT 100 FOR UPDATE SKIP LOCKED
                """, String.class, asOf);
    }

    public boolean isReferencedByCurrentFile(String fileKey) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM deliverables WHERE file_key=?) "
                        + "OR EXISTS(SELECT 1 FROM announcement_attachments WHERE file_key=?)", Boolean.class, fileKey, fileKey));
    }

    public void recordFailureAndReschedule(String fileKey, LocalDateTime notBefore) {
        jdbcTemplate.update("UPDATE file_cleanup_jobs SET attempts=attempts+1,not_before=? WHERE file_key=?", notBefore, fileKey);
    }

    public void delete(String fileKey) {
        jdbcTemplate.update("DELETE FROM file_cleanup_jobs WHERE file_key=?", fileKey);
    }
}
