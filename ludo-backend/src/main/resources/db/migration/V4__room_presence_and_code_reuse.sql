ALTER TABLE rooms
    DROP INDEX uk_rooms_code,
    ADD COLUMN active_code CHAR(6)
        GENERATED ALWAYS AS (CASE WHEN status = 'CLOSED' THEN NULL ELSE code END) STORED,
    ADD UNIQUE INDEX uk_rooms_active_code (active_code);

ALTER TABLE room_members
    ADD COLUMN connected BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN active_account_id CHAR(36)
        GENERATED ALWAYS AS (CASE WHEN left_at IS NULL THEN account_id ELSE NULL END) STORED,
    ADD UNIQUE INDEX uk_room_member_one_active (active_account_id);
