ALTER TABLE outbox_events DROP COLUMN event_type;

DROP TRIGGER advance_team_deletion_scope_on_task_write ON tasks;
DROP TRIGGER invalidate_team_deletion_on_task_create_delete ON tasks;
DROP TRIGGER invalidate_team_deletion_on_task_user_update ON tasks;
DROP TRIGGER invalidate_team_deletion_on_deliverable_write ON deliverables;
DROP FUNCTION advance_team_deletion_scope();
DROP FUNCTION invalidate_team_deletion_scope();

ALTER TABLE tasks DROP COLUMN deletion_scope_version;
DELETE FROM team_deletion_requests WHERE invalidated;
ALTER TABLE team_deletion_requests
    DROP COLUMN scope_hash,
    DROP COLUMN invalidated;
