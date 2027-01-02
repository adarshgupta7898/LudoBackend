CREATE TABLE account_switch_requests (
    id CHAR(36) NOT NULL,
    confirmation_token_hash BINARY(32) NOT NULL,
    guest_account_id CHAR(36) NOT NULL,
    guest_session_id CHAR(36) NOT NULL,
    target_account_id CHAR(36) NOT NULL,
    provider VARCHAR(16) NOT NULL,
    provider_subject_hash BINARY(32) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    completed_at TIMESTAMP(6) NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_account_switch_confirmation_token UNIQUE (confirmation_token_hash),
    CONSTRAINT fk_account_switch_guest FOREIGN KEY (guest_account_id)
        REFERENCES accounts (id) ON DELETE CASCADE,
    CONSTRAINT fk_account_switch_guest_session FOREIGN KEY (guest_session_id)
        REFERENCES auth_sessions (id) ON DELETE CASCADE,
    CONSTRAINT fk_account_switch_target FOREIGN KEY (target_account_id)
        REFERENCES accounts (id),
    CONSTRAINT chk_account_switch_provider CHECK (provider IN ('GOOGLE', 'APPLE')),
    CONSTRAINT chk_account_switch_status CHECK (status IN ('OPEN', 'CONFIRMED', 'CANCELLED', 'EXPIRED')),
    CONSTRAINT chk_account_switch_distinct_accounts CHECK (guest_account_id <> target_account_id),
    INDEX ix_account_switch_guest_status_expiry (guest_account_id, status, expires_at),
    INDEX ix_account_switch_target (target_account_id, status)
) ENGINE=InnoDB;
