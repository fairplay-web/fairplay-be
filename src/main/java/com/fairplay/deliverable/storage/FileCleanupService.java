package com.fairplay.deliverable.storage;

import com.fairplay.deliverable.exception.DeliverableException;
import java.time.Clock;
import java.time.OffsetDateTime;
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
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final LocalFileStore files;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reserve(String key) {
        jdbc.update("INSERT INTO file_cleanup_jobs(file_key, not_before) VALUES (?, ?)",
                key, OffsetDateTime.now(clock).plusHours(1));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void adopt(String key) {
        List<String> reserved = jdbc.queryForList("SELECT file_key FROM file_cleanup_jobs WHERE file_key=? FOR UPDATE", String.class, key);
        if (reserved.isEmpty() || !files.exists(key)) throw DeliverableException.storageFailure();
        jdbc.update("DELETE FROM file_cleanup_jobs WHERE file_key=?", key);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(String key) {
        if (key == null) return;
        jdbc.update("INSERT INTO file_cleanup_jobs(file_key,not_before) VALUES (?,?) ON CONFLICT(file_key) DO NOTHING",
                key, OffsetDateTime.now(clock));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void discard(String key) {
        jdbc.update("UPDATE file_cleanup_jobs SET not_before=? WHERE file_key=?", OffsetDateTime.now(clock), key);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void drain() {
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<String> due = jdbc.queryForList("""
                SELECT file_key FROM file_cleanup_jobs WHERE not_before <= ?
                ORDER BY not_before, file_key LIMIT 100 FOR UPDATE SKIP LOCKED
                """, String.class, now);
        for (String key : due) {
            // 정상 참조가 있는 원본은 정리하지 않는다.
            if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM deliverables WHERE file_key=?)", Boolean.class, key))) {
                jdbc.update("DELETE FROM file_cleanup_jobs WHERE file_key=?", key);
                continue;
            }
            try {
                files.delete(key);
                jdbc.update("DELETE FROM file_cleanup_jobs WHERE file_key=?", key);
            } catch (RuntimeException exception) {
                jdbc.update("UPDATE file_cleanup_jobs SET attempts=attempts+1,not_before=? WHERE file_key=?", now.plusMinutes(1), key);
                log.warn("산출물 파일 정리 실패; 다음 주기에 재시도합니다.");
            }
        }
    }
}
