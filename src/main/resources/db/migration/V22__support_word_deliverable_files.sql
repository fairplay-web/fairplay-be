ALTER TABLE deliverables DROP CONSTRAINT ck_deliverable_file_format;

ALTER TABLE deliverables ADD CONSTRAINT ck_deliverable_file_format CHECK (
    type <> 'FILE' OR lower(original_filename) ~ '\.(txt|md|pdf|doc|docx|ppt|pptx|xls|xlsx)$'
);
