ALTER TABLE assistant_events RENAME TO team_briefing_events;
ALTER SEQUENCE assistant_publication_position RENAME TO team_briefing_publication_position;
DELETE FROM team_briefing_events WHERE target_type='ANNOUNCEMENT';
ALTER TABLE team_briefing_events DROP CONSTRAINT assistant_events_target_type_check;
ALTER TABLE team_briefing_events DROP CONSTRAINT assistant_events_change_type_check;
ALTER TABLE team_briefing_events ADD COLUMN event_data jsonb NOT NULL DEFAULT '{}'::jsonb;
UPDATE team_briefing_events SET event_data=jsonb_strip_nulls(
    jsonb_build_object('previousStatus',from_status,'status',to_status));
ALTER TABLE team_briefing_events RENAME COLUMN change_type TO event_type;
UPDATE team_briefing_events SET event_type=CASE
 WHEN target_type='DELIVERABLE' THEN 'DELIVERABLE_' || event_type
 WHEN event_type='CREATED' THEN 'TASK_CREATED'
 WHEN event_type='COMMENT_ADDED' THEN 'TASK_COMMENT_CREATED'
 WHEN to_status='DONE' THEN 'TASK_COMPLETED'
 WHEN to_status='REVISING' THEN 'TASK_REVISING'
 ELSE 'TASK_STATUS_CHANGED' END;
ALTER TABLE team_briefing_events DROP COLUMN from_status, DROP COLUMN to_status, DROP COLUMN space_id;
ALTER TABLE team_briefing_events ALTER COLUMN team_id SET NOT NULL;
ALTER TABLE team_briefing_events ADD CONSTRAINT ck_team_briefing_target CHECK (target_type IN ('TASK','DELIVERABLE'));
ALTER TABLE team_briefing_events ADD CONSTRAINT ck_team_briefing_event_type CHECK (event_type IN (
 'TASK_CREATED','TASK_COMPLETED','TASK_REVISING','TASK_STATUS_CHANGED','TASK_DUE_CHANGED',
 'TASK_ASSIGNEES_CHANGED','TASK_COMMENT_CREATED','TASK_BECAME_OVERDUE','DELIVERABLE_CREATED','DELIVERABLE_UPDATED'));
CREATE INDEX ix_team_briefing_position ON team_briefing_events(team_id,position);
CREATE UNIQUE INDEX uk_team_briefing_overdue_deadline ON team_briefing_events(target_id,(event_data->>'dueAt'))
 WHERE event_type='TASK_BECAME_OVERDUE';
CREATE TABLE team_briefing_checkpoints (
 user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 team_id bigint NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
 position bigint NOT NULL,
 last_read_at timestamp NOT NULL,
 PRIMARY KEY(user_id,team_id)
);
INSERT INTO team_briefing_checkpoints(user_id,team_id,position,last_read_at)
SELECT acknowledgement.user_id,acknowledgement.team_key,acknowledgement.position,acknowledgement.acknowledged_at
FROM assistant_acknowledgements acknowledgement JOIN teams team ON team.id=acknowledgement.team_key
WHERE acknowledgement.view='MEMBER';
CREATE TABLE team_briefing_windows (
 token uuid PRIMARY KEY,
 user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 team_id bigint NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
 after_position bigint NOT NULL,
 through_position bigint NOT NULL,
 as_of timestamp NOT NULL,
 expires_at timestamp NOT NULL
);
CREATE INDEX ix_team_briefing_window_expiry ON team_briefing_windows(expires_at);
DROP TABLE assistant_briefings;
DROP TABLE assistant_acknowledgements;

ALTER TABLE team_briefing_events RENAME CONSTRAINT assistant_events_pkey TO team_briefing_events_pkey;
ALTER TABLE team_briefing_events RENAME CONSTRAINT assistant_events_position_key TO team_briefing_events_position_key;
ALTER TABLE team_briefing_events RENAME CONSTRAINT assistant_events_team_id_fkey TO team_briefing_events_team_id_fkey;
ALTER TABLE team_briefing_events RENAME CONSTRAINT assistant_events_actor_id_fkey TO team_briefing_events_actor_id_fkey;
ALTER INDEX ix_assistant_unpublished RENAME TO ix_team_briefing_unpublished;
ALTER SEQUENCE assistant_events_id_seq RENAME TO team_briefing_events_id_seq;
