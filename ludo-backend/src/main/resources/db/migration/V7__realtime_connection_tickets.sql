CREATE TABLE realtime_connection_tickets (
    id CHAR(36) NOT NULL,
    token_hash BINARY(32) NOT NULL,
    account_id CHAR(36) NOT NULL,
    session_id CHAR(36) NOT NULL,
    room_id CHAR(36) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    consumed_at TIMESTAMP(6) NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_realtime_ticket_hash UNIQUE (token_hash),
    CONSTRAINT fk_realtime_ticket_account FOREIGN KEY (account_id) REFERENCES accounts (id) ON DELETE CASCADE,
    CONSTRAINT fk_realtime_ticket_session FOREIGN KEY (session_id) REFERENCES auth_sessions (id) ON DELETE CASCADE,
    CONSTRAINT fk_realtime_ticket_room FOREIGN KEY (room_id) REFERENCES rooms (id) ON DELETE CASCADE,
    INDEX ix_realtime_ticket_expiration (expires_at, consumed_at),
    INDEX ix_realtime_ticket_session (session_id, consumed_at)
) ENGINE=InnoDB;
