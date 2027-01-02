ALTER TABLE match_participants
    ADD COLUMN display_name_snapshot VARCHAR(20) NOT NULL DEFAULT '';

ALTER TABLE match_history
    ADD COLUMN display_name_snapshot VARCHAR(20) NOT NULL DEFAULT '';
