CREATE TABLE team_briefing_item_reads (
 user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
 team_id bigint NOT NULL REFERENCES teams(id) ON DELETE CASCADE,
 item_id varchar(80) NOT NULL,
 position bigint NOT NULL,
 PRIMARY KEY(user_id,team_id,item_id)
);
