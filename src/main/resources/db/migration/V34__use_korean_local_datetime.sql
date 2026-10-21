-- API/business timestamps use Korean wall-clock time. Epoch session columns are infrastructure instants.
-- Preserve all-day calendar dates; timed rules move with the first occurrence's Korean calendar date.
UPDATE calendar_events
SET schedule = CASE
    WHEN schedule ->> 'mode' = 'multiple' THEN jsonb_set(schedule, '{dates}', (
        SELECT jsonb_agg(to_char(value::date + ((start_at AT TIME ZONE 'Asia/Seoul')::date
            - (start_at AT TIME ZONE 'UTC')::date), 'YYYY-MM-DD') ORDER BY value)
        FROM jsonb_array_elements_text(schedule -> 'dates') AS dates(value)))
    WHEN schedule ->> 'mode' = 'repeat' THEN
        CASE WHEN schedule ->> 'frequency' = 'weekly' THEN jsonb_set(schedule, '{weekdays}', (
            SELECT jsonb_agg((value::integer + ((start_at AT TIME ZONE 'Asia/Seoul')::date
                - (start_at AT TIME ZONE 'UTC')::date)) % 7 ORDER BY (value::integer +
                ((start_at AT TIME ZONE 'Asia/Seoul')::date - (start_at AT TIME ZONE 'UTC')::date)) % 7)
            FROM jsonb_array_elements_text(schedule -> 'weekdays') AS weekdays(value)))
        ELSE schedule END
    ELSE schedule END
WHERE NOT all_day;

UPDATE calendar_events
SET schedule = jsonb_set(schedule, '{until}', to_jsonb(to_char((schedule ->> 'until')::date
    + ((start_at AT TIME ZONE 'Asia/Seoul')::date - (start_at AT TIME ZONE 'UTC')::date), 'YYYY-MM-DD')))
WHERE NOT all_day AND schedule ->> 'mode' = 'repeat' AND schedule ->> 'until' IS NOT NULL;

-- Shift all-day instants before the common conversion so midnight labels stay on the same date.
UPDATE calendar_events SET start_at = start_at - interval '9 hours', end_at = end_at - interval '9 hours'
WHERE all_day;

DO $$
DECLARE time_column record;
BEGIN
    FOR time_column IN
        SELECT table_name, column_name FROM information_schema.columns
        WHERE table_schema = current_schema() AND data_type = 'timestamp with time zone'
    LOOP
        EXECUTE format('ALTER TABLE %I ALTER COLUMN %I TYPE timestamp without time zone USING %I AT TIME ZONE %L',
            time_column.table_name, time_column.column_name, time_column.column_name, 'Asia/Seoul');
    END LOOP;
END $$;

-- Immutable report snapshots also contain typed business timestamps.
UPDATE contribution_reports report
SET snapshot_json = jsonb_set(
    jsonb_set(report.snapshot_json, '{cutoffAt}',
        to_jsonb(to_char((report.snapshot_json ->> 'cutoffAt')::timestamptz AT TIME ZONE 'Asia/Seoul',
                        'YYYY-MM-DD"T"HH24:MI:SS.US'))),
    '{tasks}', COALESCE((
        SELECT jsonb_agg(jsonb_set(entry.value, '{completedAt}',
            to_jsonb(to_char((entry.value ->> 'completedAt')::timestamptz AT TIME ZONE 'Asia/Seoul',
                            'YYYY-MM-DD"T"HH24:MI:SS.US'))) ORDER BY entry.ordinality)
        FROM jsonb_array_elements(report.snapshot_json -> 'tasks') WITH ORDINALITY entry(value, ordinality)
    ), '[]'::jsonb));

-- Audit snapshots use known top-level business time fields; ordinary user text remains untouched.
UPDATE activity_logs audit
SET before_json = (SELECT COALESCE(jsonb_object_agg(entry.key,
        CASE WHEN entry.key IN ('startAt','endAt','dueAt','completedAt','updatedAt','lastActivityAt',
                                'teamBuildingOpensAt','teamBuildingClosesAt','opensAt','closesAt')
                  AND jsonb_typeof(entry.value) = 'string'
             THEN to_jsonb(to_char((entry.value #>> '{}')::timestamptz AT TIME ZONE 'Asia/Seoul',
                                   'YYYY-MM-DD"T"HH24:MI:SS.US'))
             ELSE entry.value END), '{}'::jsonb) FROM jsonb_each(audit.before_json) entry),
    after_json = (SELECT COALESCE(jsonb_object_agg(entry.key,
        CASE WHEN entry.key IN ('startAt','endAt','dueAt','completedAt','updatedAt','lastActivityAt',
                                'teamBuildingOpensAt','teamBuildingClosesAt','opensAt','closesAt')
                  AND jsonb_typeof(entry.value) = 'string'
             THEN to_jsonb(to_char((entry.value #>> '{}')::timestamptz AT TIME ZONE 'Asia/Seoul',
                                   'YYYY-MM-DD"T"HH24:MI:SS.US'))
             ELSE entry.value END), '{}'::jsonb) FROM jsonb_each(audit.after_json) entry);
