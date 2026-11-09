CREATE TABLE personal_notification_cursor_key (
    id integer NOT NULL,
    secret bytea NOT NULL,
    CONSTRAINT personal_notification_cursor_key_id_check CHECK ((id = 1)),
    CONSTRAINT personal_notification_cursor_key_secret_check CHECK ((octet_length(secret) = 32)),
    CONSTRAINT personal_notification_cursor_key_pkey PRIMARY KEY (id)
);

INSERT INTO personal_notification_cursor_key(id, secret)
VALUES (1, decode(replace(gen_random_uuid()::text, '-', '') || replace(gen_random_uuid()::text, '-', ''), 'hex'));
