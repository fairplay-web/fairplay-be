UPDATE tasks
SET start_at = LEAST(created_at, due_at)
WHERE start_at IS NULL;

ALTER TABLE tasks ALTER COLUMN start_at SET NOT NULL;
ALTER TABLE tasks DROP CONSTRAINT ck_task_schedule;
ALTER TABLE tasks ADD CONSTRAINT ck_task_schedule CHECK (start_at <= due_at);
