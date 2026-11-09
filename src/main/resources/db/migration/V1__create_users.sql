CREATE TABLE users (
    id uuid NOT NULL,
    google_subject varchar(255) NOT NULL,
    email varchar(320) NOT NULL,
    name varchar(255) NOT NULL,
    created_at timestamp NOT NULL,
    updated_at timestamp NOT NULL,
    last_login_at timestamp NOT NULL,
    CONSTRAINT users_google_subject_key UNIQUE (google_subject),
    CONSTRAINT users_pkey PRIMARY KEY (id)
);
