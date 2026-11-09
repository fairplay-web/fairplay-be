CREATE TABLE home_preferences (
    membership_id bigint NOT NULL,
    widgets jsonb NOT NULL,
    memo varchar(3000) NOT NULL,
    CONSTRAINT home_preferences_pkey PRIMARY KEY (membership_id),
    CONSTRAINT home_preferences_membership_id_fkey FOREIGN KEY (membership_id) REFERENCES team_memberships(id) ON DELETE CASCADE
);
