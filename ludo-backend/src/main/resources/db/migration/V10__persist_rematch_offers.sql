ALTER TABLE rooms
    ADD COLUMN rematch_request_until TIMESTAMP(6) NULL,
    ADD INDEX ix_rooms_rematch_request_until (status, rematch_request_until);

CREATE TABLE rematch_offers (
    id CHAR(36) NOT NULL,
    room_id CHAR(36) NOT NULL,
    match_id CHAR(36) NOT NULL,
    requester_account_id CHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL,
    active_room_id CHAR(36) NULL,
    declined_by_account_id CHAR(36) NULL,
    new_match_id CHAR(36) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_rematch_offers_active_room UNIQUE (active_room_id),
    CONSTRAINT fk_rematch_offers_room FOREIGN KEY (room_id) REFERENCES rooms (id),
    CONSTRAINT fk_rematch_offers_match FOREIGN KEY (match_id) REFERENCES matches (id),
    CONSTRAINT fk_rematch_offers_requester FOREIGN KEY (requester_account_id) REFERENCES accounts (id),
    CONSTRAINT fk_rematch_offers_decliner FOREIGN KEY (declined_by_account_id) REFERENCES accounts (id),
    CONSTRAINT fk_rematch_offers_new_match FOREIGN KEY (new_match_id) REFERENCES matches (id),
    CONSTRAINT chk_rematch_offers_status CHECK (status IN ('OPEN', 'ACCEPTED', 'DECLINED', 'LAPSED')),
    INDEX ix_rematch_offers_expiry (status, expires_at),
    INDEX ix_rematch_offers_match_status (match_id, status)
) ENGINE=InnoDB;

CREATE TABLE rematch_offer_participants (
    offer_id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    seat_number TINYINT UNSIGNED NOT NULL,
    player_colour VARCHAR(16) NOT NULL,
    display_name_snapshot VARCHAR(20) NOT NULL,
    accepted_at TIMESTAMP(6) NULL,
    PRIMARY KEY (offer_id, account_id),
    CONSTRAINT uk_rematch_offer_participant_seat UNIQUE (offer_id, seat_number),
    CONSTRAINT fk_rematch_participants_offer FOREIGN KEY (offer_id)
        REFERENCES rematch_offers (id) ON DELETE CASCADE,
    CONSTRAINT fk_rematch_participants_account FOREIGN KEY (account_id)
        REFERENCES accounts (id),
    CONSTRAINT chk_rematch_participants_colour CHECK (player_colour IN ('RED', 'BLUE', 'YELLOW', 'GREEN')),
    INDEX ix_rematch_offer_participants_account (account_id)
) ENGINE=InnoDB;

CREATE TABLE rematch_commands (
    match_id CHAR(36) NOT NULL,
    command_id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    command_type VARCHAR(24) NOT NULL,
    state_version BIGINT UNSIGNED NOT NULL,
    offer_id CHAR(36) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (match_id, command_id),
    CONSTRAINT fk_rematch_commands_match FOREIGN KEY (match_id) REFERENCES matches (id),
    CONSTRAINT fk_rematch_commands_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT fk_rematch_commands_offer FOREIGN KEY (offer_id) REFERENCES rematch_offers (id),
    CONSTRAINT chk_rematch_commands_type CHECK (command_type IN ('REMATCH_REQUEST', 'REMATCH_ACCEPT', 'REMATCH_DECLINE')),
    INDEX ix_rematch_commands_account (account_id)
) ENGINE=InnoDB;
