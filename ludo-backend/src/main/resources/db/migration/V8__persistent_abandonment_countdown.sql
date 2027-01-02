ALTER TABLE matches
    ADD COLUMN abandonment_deadline_at TIMESTAMP(6) NULL,
    ADD COLUMN paused_turn_deadline_at TIMESTAMP(6) NULL,
    ADD INDEX ix_matches_abandonment_deadline (phase, abandonment_deadline_at);
