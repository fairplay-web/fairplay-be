ALTER TABLE tasks
    ADD COLUMN last_activity_at TIMESTAMPTZ,
    ADD COLUMN completion_reviewer_id UUID REFERENCES users (id);

UPDATE tasks SET last_activity_at = updated_at;
ALTER TABLE tasks ALTER COLUMN last_activity_at SET NOT NULL;
