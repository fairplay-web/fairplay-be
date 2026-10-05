-- Completion review transitions are derived states and do not revoke deletion consent.
-- Track explicit user mutations separately from the optimistic task version.
ALTER TABLE tasks ADD COLUMN deletion_scope_version BIGINT NOT NULL DEFAULT 0 CHECK (deletion_scope_version >= 0);
UPDATE tasks SET deletion_scope_version = version;

-- Keep existing task entity/repository code unchanged: the team deletion feature
-- derives its own revision when an existing task write increments the task version.
CREATE FUNCTION advance_team_deletion_scope() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.version IS DISTINCT FROM NEW.version AND NOT (
        (OLD.status = 'IN_PROGRESS' AND NEW.status = 'PENDING_APPROVAL'
         OR OLD.status = 'PENDING_APPROVAL' AND NEW.status IN ('IN_PROGRESS', 'DONE'))
        AND ROW(OLD.title, OLD.description, OLD.weight, OLD.due_at, OLD.completion_reviewer_id)
            IS NOT DISTINCT FROM ROW(NEW.title, NEW.description, NEW.weight, NEW.due_at, NEW.completion_reviewer_id)
    ) THEN
        NEW.deletion_scope_version := OLD.deletion_scope_version + 1;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER advance_team_deletion_scope_on_task_write
    BEFORE UPDATE ON tasks FOR EACH ROW EXECUTE FUNCTION advance_team_deletion_scope();

-- Once changed, the original scope cannot become valid again by deleting a newly added item.
ALTER TABLE team_deletion_requests ADD COLUMN invalidated BOOLEAN NOT NULL DEFAULT FALSE;

CREATE FUNCTION invalidate_team_deletion_scope() RETURNS TRIGGER LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        UPDATE team_deletion_requests SET invalidated=TRUE WHERE team_id=OLD.team_id AND NOT invalidated;
        RETURN OLD;
    END IF;
    UPDATE team_deletion_requests SET invalidated=TRUE WHERE team_id=NEW.team_id AND NOT invalidated;
    RETURN NEW;
END;
$$;

CREATE TRIGGER invalidate_team_deletion_on_task_create_delete
    AFTER INSERT OR DELETE ON tasks FOR EACH ROW EXECUTE FUNCTION invalidate_team_deletion_scope();
CREATE TRIGGER invalidate_team_deletion_on_task_user_update
    AFTER UPDATE ON tasks FOR EACH ROW
    WHEN (OLD.deletion_scope_version IS DISTINCT FROM NEW.deletion_scope_version)
    EXECUTE FUNCTION invalidate_team_deletion_scope();
CREATE TRIGGER invalidate_team_deletion_on_deliverable_write
    AFTER INSERT OR UPDATE OR DELETE ON deliverables FOR EACH ROW EXECUTE FUNCTION invalidate_team_deletion_scope();
