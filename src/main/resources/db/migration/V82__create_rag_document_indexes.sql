CREATE TABLE rag_document_indexes (
    deliverable_id bigint NOT NULL,
    source_version bigint NOT NULL,
    status varchar(16) NOT NULL,
    failure_code varchar(40),
    execution_id uuid,
    attempts integer DEFAULT 0 NOT NULL,
    next_attempt_at timestamp NOT NULL,
    started_at timestamp,
    updated_at timestamp NOT NULL,
    CONSTRAINT rag_document_indexes_check CHECK ((((status)::text = 'FAILED'::text) = (failure_code IS NOT NULL))),
    CONSTRAINT rag_document_indexes_check1 CHECK (((execution_id IS NULL) OR (((status)::text = 'PREPARING'::text) AND (started_at IS NOT NULL)))),
    CONSTRAINT rag_document_indexes_status_check CHECK (status IN ('PREPARING', 'READY', 'FAILED', 'UNSUPPORTED')),
    CONSTRAINT rag_document_indexes_pkey PRIMARY KEY (deliverable_id),
    CONSTRAINT rag_document_indexes_deliverable_id_fkey FOREIGN KEY (deliverable_id) REFERENCES deliverables(id) ON DELETE CASCADE
);

CREATE INDEX ix_rag_pending ON rag_document_indexes (next_attempt_at, deliverable_id) WHERE ((status)::text = 'PREPARING'::text);
