ALTER TABLE team_deletion_requests ADD COLUMN cancelled BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE team_deletion_consents ADD COLUMN responded BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE team_deletion_consents SET responded=TRUE WHERE agreed;
ALTER TABLE team_deletion_consents ADD CONSTRAINT ck_team_deletion_consent_response CHECK (NOT agreed OR responded);
