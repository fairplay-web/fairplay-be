ALTER TABLE space_ai_policies
    DROP COLUMN prompt_version,
    DROP COLUMN rubric_version;

ALTER TABLE task_ai_evaluations
    DROP COLUMN prompt_version,
    DROP COLUMN rubric_version;
