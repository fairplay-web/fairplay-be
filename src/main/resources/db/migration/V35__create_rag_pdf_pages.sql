CREATE TABLE rag_pdf_pages (
    deliverable_id bigint NOT NULL,
    source_version bigint NOT NULL,
    page_number integer NOT NULL,
    content text NOT NULL,
    CONSTRAINT rag_pdf_pages_page_number_check CHECK ((page_number > 0)),
    CONSTRAINT rag_pdf_pages_pkey PRIMARY KEY (deliverable_id, source_version, page_number),
    CONSTRAINT rag_pdf_pages_deliverable_id_fkey FOREIGN KEY (deliverable_id) REFERENCES rag_document_indexes(deliverable_id) ON DELETE CASCADE
);
