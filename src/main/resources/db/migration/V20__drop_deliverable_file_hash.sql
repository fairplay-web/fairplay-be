ALTER TABLE deliverables DROP CONSTRAINT ck_deliverable_payload;
ALTER TABLE deliverables DROP COLUMN sha256;
ALTER TABLE deliverables ADD CONSTRAINT ck_deliverable_payload CHECK (
    (type = 'TEXT' AND text IS NOT NULL AND file_key IS NULL
        AND original_filename IS NULL AND content_type IS NULL AND size_bytes IS NULL)
    OR (type = 'FILE' AND text IS NULL AND file_key IS NOT NULL AND original_filename IS NOT NULL
        AND content_type IS NOT NULL AND size_bytes BETWEEN 1 AND 10485760)
);
