ALTER TABLE evaluation_rounds
    ADD COLUMN work_history_available BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN work_snapshot_at TIMESTAMP;

-- Existing deadlines before the history baseline cannot be reconstructed reliably.
UPDATE evaluation_rounds
SET work_history_available = FALSE
WHERE type = 'MID'
  AND (status = 'CLOSED' OR (status = 'OPEN' AND closes_at <= CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul'));

CREATE TABLE task_work_history (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    team_id BIGINT NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
    task_id BIGINT NOT NULL,
    recorded_at TIMESTAMP NOT NULL,
    status VARCHAR(20),
    due_at TIMESTAMP,
    weight INTEGER,
    allocations JSONB NOT NULL
);

CREATE INDEX ix_task_work_history_as_of
    ON task_work_history (team_id, task_id, recorded_at DESC, id DESC);

INSERT INTO task_work_history (team_id, task_id, recorded_at, status, due_at, weight, allocations)
SELECT task.team_id, task.id, CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul',
       task.status, task.due_at, task.weight,
       COALESCE(jsonb_object_agg(assignment.user_id, assignment.allocation_percent)
           FILTER (WHERE assignment.user_id IS NOT NULL), '{}'::jsonb)
FROM tasks task
LEFT JOIN task_assignments assignment ON assignment.task_id = task.id
GROUP BY task.id;

CREATE TABLE mid_feedback_work_snapshots (
    round_id BIGINT NOT NULL REFERENCES evaluation_rounds(id) ON DELETE CASCADE,
    team_id BIGINT NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id),
    completed_task_count BIGINT NOT NULL,
    in_progress_task_count BIGINT NOT NULL,
    overdue_task_count BIGINT NOT NULL,
    completed_work_share_percent NUMERIC(7, 4),
    PRIMARY KEY (round_id, team_id, user_id)
);
