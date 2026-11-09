CREATE TABLE file_cleanup_jobs (
    file_key varchar(100) NOT NULL,
    not_before timestamp NOT NULL,
    attempts integer DEFAULT 0 NOT NULL,
    CONSTRAINT file_cleanup_jobs_pkey PRIMARY KEY (file_key)
);

CREATE INDEX idx_file_cleanup_due ON file_cleanup_jobs (not_before);
