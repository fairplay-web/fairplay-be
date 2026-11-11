ALTER TABLE tasks ADD COLUMN delay_reason varchar(500);
ALTER TABLE tasks ADD COLUMN delay_reason_author_id uuid REFERENCES users(id) ON DELETE SET NULL;
ALTER TABLE tasks ADD COLUMN delay_reason_updated_at timestamp;
ALTER TABLE tasks ADD CONSTRAINT ck_task_delay_reason_metadata CHECK (
    (delay_reason IS NULL AND delay_reason_author_id IS NULL AND delay_reason_updated_at IS NULL)
    OR (delay_reason IS NOT NULL AND length(btrim(delay_reason)) BETWEEN 1 AND 500 AND delay_reason_updated_at IS NOT NULL)
);
