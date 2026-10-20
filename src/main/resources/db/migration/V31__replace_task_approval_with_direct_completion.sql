ALTER TABLE tasks ADD COLUMN completed_at TIMESTAMPTZ;

-- 완료 작업의 산정 기준 시각을 보존한 뒤 승인 저장 구조를 제거한다.
UPDATE tasks task
SET completed_at = COALESCE((
    SELECT approval.decided_at
    FROM task_approvals approval
    WHERE approval.task_id = task.id AND approval.status = 'APPROVED'
    ORDER BY approval.decided_at DESC, approval.id DESC
    LIMIT 1
), task.updated_at)
WHERE task.status = 'DONE';

UPDATE tasks SET status = 'IN_PROGRESS' WHERE status = 'PENDING_APPROVAL';

ALTER TABLE tasks
    DROP COLUMN completion_reviewer_id,
    ADD CONSTRAINT ck_task_status CHECK (status IN ('TODO', 'IN_PROGRESS', 'DONE', 'REVISING')),
    ADD CONSTRAINT ck_task_completion CHECK (
        (status = 'DONE' AND completed_at IS NOT NULL)
        OR (status <> 'DONE' AND completed_at IS NULL));

ALTER TABLE teams DROP COLUMN deputy_id;
DROP TABLE task_approvals;

-- 공개 여부와 계산 결과는 유지하고 저장 리포트의 입력 명칭만 새 계약으로 전환한다.
UPDATE contribution_reports report
SET snapshot_json = jsonb_set(
    jsonb_set(report.snapshot_json, '{tasks}', COALESCE((
        SELECT jsonb_agg((entry.value - 'approvalId' - 'approvedAt')
            || jsonb_build_object('completedAt', entry.value -> 'approvedAt') ORDER BY entry.ordinality)
        FROM jsonb_array_elements(report.snapshot_json -> 'tasks') WITH ORDINALITY entry(value, ordinality)
    ), '[]'::jsonb)),
    '{members}', COALESCE((
        SELECT jsonb_agg((entry.value - 'approvedWorkUnits')
            || jsonb_build_object('completedWorkUnits', entry.value -> 'approvedWorkUnits') ORDER BY entry.ordinality)
        FROM jsonb_array_elements(report.snapshot_json -> 'members') WITH ORDINALITY entry(value, ordinality)
    ), '[]'::jsonb));
