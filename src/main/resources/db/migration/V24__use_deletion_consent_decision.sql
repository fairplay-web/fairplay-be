ALTER TABLE team_deletion_consents ADD COLUMN decision VARCHAR(16);
UPDATE team_deletion_consents SET decision = CASE
    WHEN NOT responded THEN 'UNANSWERED'
    WHEN agreed THEN 'AGREED'
    ELSE 'REJECTED'
END;
ALTER TABLE team_deletion_consents
    ALTER COLUMN decision SET NOT NULL,
    DROP CONSTRAINT ck_team_deletion_consent_time,
    DROP CONSTRAINT ck_team_deletion_consent_response,
    DROP COLUMN agreed,
    DROP COLUMN responded,
    ADD CONSTRAINT ck_team_deletion_consent_decision
        CHECK (decision IN ('UNANSWERED', 'AGREED', 'REJECTED')),
    ADD CONSTRAINT ck_team_deletion_consent_time
        CHECK ((decision = 'AGREED' AND consented_at IS NOT NULL)
            OR (decision <> 'AGREED' AND consented_at IS NULL));
