ALTER TABLE tasks ALTER COLUMN completion_reviewer_id SET NOT NULL;

ALTER TABLE deliverables DROP CONSTRAINT deliverables_type_check;
ALTER TABLE deliverables DROP CONSTRAINT ck_deliverable_payload;
ALTER TABLE deliverables RENAME COLUMN text_or_url TO text;
ALTER TABLE deliverables ADD CONSTRAINT ck_deliverable_type CHECK (type IN ('TEXT', 'FILE'));
ALTER TABLE deliverables ADD CONSTRAINT ck_deliverable_payload CHECK (
    (type = 'TEXT' AND text IS NOT NULL AND file_key IS NULL
        AND original_filename IS NULL AND content_type IS NULL AND size_bytes IS NULL AND sha256 IS NULL)
    OR (type = 'FILE' AND text IS NULL AND file_key IS NOT NULL AND original_filename IS NOT NULL
        AND content_type IS NOT NULL AND size_bytes BETWEEN 1 AND 10485760 AND sha256 IS NOT NULL)
);
ALTER TABLE deliverables ADD CONSTRAINT ck_deliverable_file_format CHECK (
    type <> 'FILE' OR lower(original_filename) ~ '\.(txt|md|pdf|hwp|hwpx|ppt|pptx|xls|xlsx)$'
);
