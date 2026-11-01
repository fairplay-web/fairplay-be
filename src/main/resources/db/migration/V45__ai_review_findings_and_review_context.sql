ALTER TABLE task_ai_reviews ADD COLUMN completed_at TIMESTAMP;
ALTER TABLE task_ai_reviews ADD COLUMN review_policy_version INTEGER NOT NULL DEFAULT 0;

-- 과거 자료명·버전·실제 완료 시각은 현재 자료나 updated_at으로 추정하지 않는다.
UPDATE task_ai_reviews review
SET result_json = jsonb_build_object(
    'summary', review.result_json->'summary',
    'strengths', review.result_json->'strengths',
    'findings', COALESCE((
        SELECT jsonb_agg(jsonb_build_object(
            'type', item->'type',
            'title', item->'issue',
            'description', item->'issue',
            'action', item->'suggestion',
            'requirementQuote', NULL,
            'references', item->'references'
        ) ORDER BY ordinal)
        FROM jsonb_array_elements(review.result_json->'improvements') WITH ORDINALITY AS items(item, ordinal)
    ), '[]'::jsonb),
    'limitations', review.result_json->'limitations',
    'reviewedSources', '[]'::jsonb
)
WHERE status = 'COMPLETED';

UPDATE task_ai_reviews SET is_current = FALSE;
-- 배포 전 예약·처리 중 작업은 이전 정책으로 요청됐으므로 새 요청으로만 실행한다.
UPDATE task_ai_reviews
SET status = 'FAILED', failure_code = 'REVIEW_INTERRUPTED', updated_at = timezone('Asia/Seoul', CURRENT_TIMESTAMP)
WHERE status IN ('PENDING', 'PROCESSING');

ALTER TABLE task_ai_reviews ALTER COLUMN review_policy_version DROP DEFAULT;
ALTER TABLE task_ai_reviews ADD CONSTRAINT ck_review_policy_version CHECK (review_policy_version >= 0);
ALTER TABLE task_ai_reviews ADD CONSTRAINT ck_review_completion_time CHECK (
    (status = 'COMPLETED' AND (completed_at IS NOT NULL OR review_policy_version = 0))
    OR (status <> 'COMPLETED' AND completed_at IS NULL)
);
