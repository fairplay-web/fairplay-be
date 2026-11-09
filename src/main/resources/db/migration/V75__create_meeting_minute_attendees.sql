CREATE TABLE meeting_minute_attendees (
    meeting_minute_id bigint NOT NULL,
    user_id uuid NOT NULL,
    CONSTRAINT meeting_minute_attendees_pkey PRIMARY KEY (meeting_minute_id, user_id),
    CONSTRAINT meeting_minute_attendees_meeting_minute_id_fkey FOREIGN KEY (meeting_minute_id) REFERENCES meeting_minutes(id) ON DELETE CASCADE,
    CONSTRAINT meeting_minute_attendees_user_id_fkey FOREIGN KEY (user_id) REFERENCES users(id)
);
