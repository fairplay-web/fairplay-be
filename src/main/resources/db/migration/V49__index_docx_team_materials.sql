CREATE TABLE rag_docx_texts (
    deliverable_id BIGINT NOT NULL REFERENCES rag_document_indexes(deliverable_id) ON DELETE CASCADE,
    source_version BIGINT NOT NULL,
    content TEXT NOT NULL,
    PRIMARY KEY (deliverable_id, source_version)
);

INSERT INTO rag_document_indexes (deliverable_id, source_version, status, next_attempt_at, updated_at)
SELECT id, version, 'PREPARING', CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul',
       CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Seoul'
FROM deliverables
WHERE type = 'FILE' AND lower(original_filename) LIKE '%.docx'
ON CONFLICT (deliverable_id) DO UPDATE
SET source_version = EXCLUDED.source_version, status = EXCLUDED.status,
    next_attempt_at = EXCLUDED.next_attempt_at, updated_at = EXCLUDED.updated_at
WHERE rag_document_indexes.status = 'UNSUPPORTED';
