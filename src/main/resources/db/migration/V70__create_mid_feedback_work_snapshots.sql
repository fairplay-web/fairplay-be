CREATE TABLE mid_feedback_work_snapshots (
    round_id bigint NOT NULL,
    team_id bigint NOT NULL,
    user_id uuid NOT NULL,
    completed_task_count bigint NOT NULL,
    in_progress_task_count bigint NOT NULL,
    overdue_task_count bigint NOT NULL,
    completed_work_share_percent numeric(7,4),
    CONSTRAINT mid_feedback_work_snapshots_pkey PRIMARY KEY (round_id, team_id, user_id),
    CONSTRAINT mid_feedback_work_snapshots_round_id_fkey FOREIGN KEY (round_id) REFERENCES evaluation_rounds(id) ON DELETE CASCADE,
    CONSTRAINT mid_feedback_work_snapshots_team_id_fkey FOREIGN KEY (team_id) REFERENCES teams(id) ON DELETE CASCADE,
    CONSTRAINT mid_feedback_work_snapshots_user_id_fkey FOREIGN KEY (user_id) REFERENCES users(id)
);
