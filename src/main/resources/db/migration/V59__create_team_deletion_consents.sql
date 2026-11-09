CREATE TABLE team_deletion_consents (
    request_id bigint NOT NULL,
    user_id uuid NOT NULL,
    consented_at timestamp,
    decision varchar(16) NOT NULL,
    CONSTRAINT ck_team_deletion_consent_decision CHECK (decision IN ('UNANSWERED', 'AGREED', 'REJECTED')),
    CONSTRAINT ck_team_deletion_consent_time CHECK (((((decision)::text = 'AGREED'::text) AND (consented_at IS NOT NULL)) OR (((decision)::text <> 'AGREED'::text) AND (consented_at IS NULL)))),
    CONSTRAINT team_deletion_consents_pkey PRIMARY KEY (request_id, user_id),
    CONSTRAINT team_deletion_consents_request_id_fkey FOREIGN KEY (request_id) REFERENCES team_deletion_requests(id) ON DELETE CASCADE,
    CONSTRAINT team_deletion_consents_user_id_fkey FOREIGN KEY (user_id) REFERENCES users(id)
);

CREATE INDEX idx_team_deletion_consents_request ON team_deletion_consents (request_id);
