ALTER TABLE rag_chunks
    ADD COLUMN korean_body_tokens TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN korean_context_tokens TEXT[] NOT NULL DEFAULT '{}',
    ADD COLUMN keyword_rule_version INTEGER NOT NULL DEFAULT 0 CHECK (keyword_rule_version >= 0);

CREATE INDEX ix_rag_keyword_rebuild ON rag_chunks(keyword_rule_version, id);
