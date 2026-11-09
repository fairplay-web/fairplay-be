CREATE TABLE task_work_history (
    id bigint GENERATED ALWAYS AS IDENTITY,
    team_id bigint NOT NULL,
    task_id bigint NOT NULL,
    recorded_at timestamp NOT NULL,
    status varchar(20),
    due_at timestamp,
    weight integer,
    allocations jsonb NOT NULL,
    CONSTRAINT task_work_history_pkey PRIMARY KEY (id),
    CONSTRAINT task_work_history_team_id_fkey FOREIGN KEY (team_id) REFERENCES teams(id) ON DELETE CASCADE
);

CREATE INDEX ix_task_work_history_as_of ON task_work_history (team_id, task_id, recorded_at DESC, id DESC);
