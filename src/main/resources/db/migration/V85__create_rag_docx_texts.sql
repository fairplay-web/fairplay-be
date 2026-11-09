CREATE TABLE rag_docx_texts (
    deliverable_id bigint NOT NULL,
    source_version bigint NOT NULL,
    content text NOT NULL,
    CONSTRAINT rag_docx_texts_pkey PRIMARY KEY (deliverable_id, source_version),
    CONSTRAINT rag_docx_texts_deliverable_id_fkey FOREIGN KEY (deliverable_id) REFERENCES rag_document_indexes(deliverable_id) ON DELETE CASCADE
);
