ALTER TABLE task_ai_evaluations DROP COLUMN input_manifest;
DROP TABLE ai_evaluation_attempts;
DROP TABLE space_ai_policies;

-- approval_id의 유일 제약으로 승인별 중복 예약을 방지한다.
ALTER TABLE outbox_events
    DROP COLUMN payload_json,
    DROP COLUMN idempotency_key;
