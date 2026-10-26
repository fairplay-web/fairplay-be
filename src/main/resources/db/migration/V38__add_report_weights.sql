ALTER TABLE spaces ADD COLUMN report_weights JSONB;

ALTER TABLE spaces ADD CONSTRAINT ck_space_report_weights CHECK (
    report_weights IS NULL OR (
        jsonb_typeof(report_weights) = 'object'
        AND report_weights ?& ARRAY['taskPercent', 'midPercent', 'finalPercent']
        AND jsonb_typeof(report_weights -> 'taskPercent') = 'number'
        AND jsonb_typeof(report_weights -> 'midPercent') = 'number'
        AND jsonb_typeof(report_weights -> 'finalPercent') = 'number'
        AND (report_weights ->> 'taskPercent') ~ '^(0|[1-9][0-9]?|100)$'
        AND (report_weights ->> 'midPercent') ~ '^(0|[1-9][0-9]?|100)$'
        AND (report_weights ->> 'finalPercent') ~ '^(0|[1-9][0-9]?|100)$'
        AND CAST(report_weights ->> 'taskPercent' AS integer)
            + CAST(report_weights ->> 'midPercent' AS integer)
            + CAST(report_weights ->> 'finalPercent' AS integer) = 100
    ) IS TRUE
);

-- 기존 결과는 고정 산식으로 계산되었으므로 값을 재계산하지 않고 비율만 명시한다.
UPDATE contribution_reports
SET snapshot_json = snapshot_json || '{"weights":{"taskPercent":70,"midPercent":10,"finalPercent":20}}'::jsonb;

UPDATE spaces space
SET report_weights = '{"taskPercent":70,"midPercent":10,"finalPercent":20}'::jsonb
WHERE EXISTS (
    SELECT 1 FROM contribution_reports report JOIN teams team ON team.id = report.team_id
    WHERE team.space_id = space.id
);
