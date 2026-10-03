-- Legacy timestamp values were recorded as Asia/Seoul wall time.
-- Explicit conversion preserves the instant independently of the DB session time zone.
ALTER TABLE spaces
    ALTER COLUMN start_at TYPE TIMESTAMPTZ USING start_at AT TIME ZONE 'Asia/Seoul',
    ALTER COLUMN end_at TYPE TIMESTAMPTZ USING end_at AT TIME ZONE 'Asia/Seoul';
ALTER TABLE space_memberships
    ALTER COLUMN joined_at TYPE TIMESTAMPTZ USING joined_at AT TIME ZONE 'Asia/Seoul';
ALTER TABLE space_join_codes
    ALTER COLUMN created_at TYPE TIMESTAMPTZ USING created_at AT TIME ZONE 'Asia/Seoul',
    ALTER COLUMN expires_at TYPE TIMESTAMPTZ USING expires_at AT TIME ZONE 'Asia/Seoul';
ALTER TABLE teams
    ALTER COLUMN created_at TYPE TIMESTAMPTZ USING created_at AT TIME ZONE 'Asia/Seoul';
ALTER TABLE team_memberships
    ALTER COLUMN requested_at TYPE TIMESTAMPTZ USING requested_at AT TIME ZONE 'Asia/Seoul',
    ALTER COLUMN decided_at TYPE TIMESTAMPTZ USING decided_at AT TIME ZONE 'Asia/Seoul';
ALTER TABLE tasks
    ALTER COLUMN due_at TYPE TIMESTAMPTZ USING due_at AT TIME ZONE 'Asia/Seoul',
    ALTER COLUMN created_at TYPE TIMESTAMPTZ USING created_at AT TIME ZONE 'Asia/Seoul',
    ALTER COLUMN updated_at TYPE TIMESTAMPTZ USING updated_at AT TIME ZONE 'Asia/Seoul';
