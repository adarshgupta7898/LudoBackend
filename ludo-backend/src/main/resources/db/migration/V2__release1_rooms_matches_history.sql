CREATE TABLE rooms (
    id CHAR(36) NOT NULL,
    code CHAR(6) NOT NULL,
    invitation_token_hash BINARY(32) NOT NULL,
    creator_account_id CHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_rooms_code UNIQUE (code),
    CONSTRAINT uk_rooms_invitation_hash UNIQUE (invitation_token_hash),
    CONSTRAINT fk_rooms_creator FOREIGN KEY (creator_account_id) REFERENCES accounts (id),
    CONSTRAINT chk_rooms_status CHECK (status IN ('LOBBY', 'IN_MATCH', 'CLOSED'))
) ENGINE=InnoDB;

CREATE TABLE room_members (
    room_id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    seat_number TINYINT UNSIGNED NULL,
    ready_state BOOLEAN NOT NULL DEFAULT FALSE,
    joined_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    left_at TIMESTAMP(6) NULL,
    deliberately_left BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (room_id, account_id),
    CONSTRAINT fk_room_members_room FOREIGN KEY (room_id) REFERENCES rooms (id) ON DELETE CASCADE,
    CONSTRAINT fk_room_members_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT chk_room_members_seat CHECK (seat_number IS NULL OR seat_number BETWEEN 0 AND 3),
    UNIQUE INDEX uk_room_members_seat (room_id, seat_number),
    INDEX ix_room_members_account (account_id)
) ENGINE=InnoDB;

CREATE TABLE matches (
    id CHAR(36) NOT NULL,
    room_id CHAR(36) NOT NULL,
    state_version BIGINT UNSIGNED NOT NULL DEFAULT 1,
    phase VARCHAR(24) NOT NULL,
    current_player_id VARCHAR(36) NULL,
    turn_deadline_at TIMESTAMP(6) NULL,
    game_state_json JSON NOT NULL,
    outcome VARCHAR(24) NULL,
    started_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    ended_at TIMESTAMP(6) NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_matches_room FOREIGN KEY (room_id) REFERENCES rooms (id),
    INDEX ix_matches_room (room_id),
    INDEX ix_matches_deadline (phase, turn_deadline_at)
) ENGINE=InnoDB;

CREATE TABLE match_participants (
    match_id CHAR(36) NOT NULL,
    account_id CHAR(36) NULL,
    seat_number TINYINT UNSIGNED NOT NULL,
    player_colour VARCHAR(16) NOT NULL,
    control_mode VARCHAR(16) NOT NULL,
    missed_turns TINYINT UNSIGNED NOT NULL DEFAULT 0,
    disconnected_at TIMESTAMP(6) NULL,
    deliberately_left BOOLEAN NOT NULL DEFAULT FALSE,
    original_human BOOLEAN NOT NULL DEFAULT TRUE,
    PRIMARY KEY (match_id, seat_number),
    CONSTRAINT fk_match_participants_match FOREIGN KEY (match_id) REFERENCES matches (id) ON DELETE CASCADE,
    CONSTRAINT fk_match_participants_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT chk_match_participants_control CHECK (control_mode IN ('HUMAN', 'BOT')),
    CONSTRAINT chk_match_participants_colour CHECK (player_colour IN ('RED', 'BLUE', 'YELLOW', 'GREEN')),
    INDEX ix_match_participants_account (account_id)
) ENGINE=InnoDB;

CREATE TABLE match_commands (
    match_id CHAR(36) NOT NULL,
    command_id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    command_type VARCHAR(32) NOT NULL,
    state_version BIGINT UNSIGNED NOT NULL,
    response_state_json JSON NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (match_id, command_id),
    CONSTRAINT fk_match_commands_match FOREIGN KEY (match_id) REFERENCES matches (id) ON DELETE CASCADE,
    CONSTRAINT fk_match_commands_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    INDEX ix_match_commands_account (account_id)
) ENGINE=InnoDB;

CREATE TABLE match_events (
    id CHAR(36) NOT NULL,
    match_id CHAR(36) NOT NULL,
    event_type VARCHAR(32) NOT NULL,
    state_version BIGINT UNSIGNED NOT NULL,
    payload_json JSON NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT fk_match_events_match FOREIGN KEY (match_id) REFERENCES matches (id) ON DELETE CASCADE,
    INDEX ix_match_events_match_version (match_id, state_version)
) ENGINE=InnoDB;

CREATE TABLE match_history (
    match_id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    result VARCHAR(24) NOT NULL,
    player_colour VARCHAR(16) NOT NULL,
    duration_seconds INT UNSIGNED NOT NULL,
    played_at TIMESTAMP(6) NOT NULL,
    deidentified BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (match_id, account_id),
    CONSTRAINT fk_match_history_match FOREIGN KEY (match_id) REFERENCES matches (id),
    CONSTRAINT fk_match_history_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    INDEX ix_match_history_account (account_id, played_at)
) ENGINE=InnoDB;

CREATE TABLE player_statistics (
    account_id CHAR(36) NOT NULL,
    played INT UNSIGNED NOT NULL DEFAULT 0,
    won INT UNSIGNED NOT NULL DEFAULT 0,
    lost INT UNSIGNED NOT NULL DEFAULT 0,
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (account_id),
    CONSTRAINT fk_player_statistics_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE player_blocks (
    blocker_account_id CHAR(36) NOT NULL,
    blocked_account_id CHAR(36) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (blocker_account_id, blocked_account_id),
    CONSTRAINT fk_player_blocks_blocker FOREIGN KEY (blocker_account_id) REFERENCES accounts (id) ON DELETE CASCADE,
    CONSTRAINT fk_player_blocks_blocked FOREIGN KEY (blocked_account_id) REFERENCES accounts (id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE moderation_reports (
    id CHAR(36) NOT NULL,
    reporter_account_id CHAR(36) NOT NULL,
    reported_account_id CHAR(36) NOT NULL,
    category VARCHAR(32) NOT NULL,
    details VARCHAR(500) NULL,
    status VARCHAR(16) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    reviewed_at TIMESTAMP(6) NULL,
    reviewer_account_id CHAR(36) NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_moderation_reports_reporter FOREIGN KEY (reporter_account_id) REFERENCES accounts (id),
    CONSTRAINT fk_moderation_reports_reported FOREIGN KEY (reported_account_id) REFERENCES accounts (id),
    CONSTRAINT fk_moderation_reports_reviewer FOREIGN KEY (reviewer_account_id) REFERENCES accounts (id),
    CONSTRAINT chk_moderation_report_category CHECK (category IN ('OFFENSIVE_NAME', 'CHEATING', 'ABUSIVE_REACTIONS', 'OTHER')),
    CONSTRAINT chk_moderation_report_status CHECK (status IN ('OPEN', 'REVIEWED', 'DISMISSED')),
    INDEX ix_moderation_reports_status (status, created_at)
) ENGINE=InnoDB;
