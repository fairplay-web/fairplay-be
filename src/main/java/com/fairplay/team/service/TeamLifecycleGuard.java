package com.fairplay.team.service;

import com.fairplay.task.exception.TaskException;
import com.fairplay.team.exception.TeamException;
import java.util.List;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Work shares a team gate; membership/deletion changes hold it exclusively until commit. */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class TeamLifecycleGuard {
    private final JdbcTemplate jdbcTemplate;

    public void acquireExclusiveTeamLock(Long teamId) {
        lock(teamId, false);
    }

    public void acquireSharedTeamLock(Long teamId) {
        lock(teamId, true);
    }

    public void acquireSharedTeamLockForTask(Long taskId) {
        acquireSharedTeamLockForTask(taskId, TaskException::notFound);
    }

    public void acquireSharedTeamLockForTask(Long taskId, Supplier<? extends RuntimeException> notFound) {
        List<Long> teams = jdbcTemplate.queryForList("SELECT team_id FROM tasks WHERE id=?", Long.class, taskId);
        if (teams.isEmpty()) throw notFound.get();
        acquireSharedTeamLock(teams.get(0));
    }

    public void requireWorkUnlocked(Long teamId) {
        Boolean frozen = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM team_deletion_requests r JOIN teams t ON t.id=r.team_id
                    WHERE r.team_id=? AND NOT r.cancelled
                        AND r.target_membership_version=t.membership_version
                )
                """, Boolean.class, teamId);
        if (Boolean.TRUE.equals(frozen)) throw TeamException.workFrozenForDeletion();
    }

    private void lock(Long teamId, boolean shared) {
        // Scope the key by schema so isolated integration schemas cannot lock each other.
        String function = shared ? "pg_advisory_xact_lock_shared" : "pg_advisory_xact_lock";
        jdbcTemplate.query("SELECT " + function + "(hashtextextended(current_schema() || ':fairplay-team:' || ?, 0))",
                result -> { }, teamId.toString());
    }
}
