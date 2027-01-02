ALTER TABLE room_members
    ADD COLUMN disconnected_at TIMESTAMP(6) NULL,
    ADD INDEX ix_room_members_disconnected_at (disconnected_at);
