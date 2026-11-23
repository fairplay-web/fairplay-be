ALTER TABLE personal_notification_outbox ADD COLUMN task_due_at timestamp;

ALTER TABLE personal_notification_outbox ADD CONSTRAINT ck_task_deadline_notification_due_at CHECK (
    type NOT IN ('TASK_DEADLINE_IN_THREE_DAYS', 'TASK_DEADLINE_TOMORROW', 'TASK_DUE_TODAY')
    OR task_due_at IS NOT NULL
);

CREATE INDEX ix_notification_outbox_task_deadline
    ON personal_notification_outbox (type, task_id, task_due_at, recipient_id)
    WHERE type IN ('TASK_DEADLINE_IN_THREE_DAYS', 'TASK_DEADLINE_TOMORROW', 'TASK_DUE_TODAY');

CREATE INDEX ix_tasks_open_deadline ON tasks (due_at, id)
    WHERE status IN ('TODO', 'IN_PROGRESS', 'REVISING');
