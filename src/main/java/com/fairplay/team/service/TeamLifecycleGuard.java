package com.fairplay.team.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Serialize only team lifecycle operations without changing existing work services. */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class TeamLifecycleGuard {
    private final JdbcTemplate jdbc;

    public void lifecycle(Long teamId) {
        // Scope the key by schema so isolated integration schemas cannot lock each other.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(current_schema() || ':fairplay-team:' || ?, 0))",
                result -> { }, teamId.toString());
    }
}
