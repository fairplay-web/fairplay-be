ALTER TABLE tasks ADD COLUMN start_at TIMESTAMPTZ;
ALTER TABLE tasks ADD CONSTRAINT ck_task_schedule CHECK (start_at IS NULL OR start_at <= due_at);
