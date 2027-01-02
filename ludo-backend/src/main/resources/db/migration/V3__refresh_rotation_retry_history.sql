CREATE TABLE auth_refresh_rotations (
    session_id CHAR(36) NOT NULL,
    old_token_hash BINARY(32) NOT NULL,
    request_id CHAR(36) NOT NULL,
    replacement_token_hash BINARY(32) NOT NULL,
    response_ciphertext VARBINARY(8192) NOT NULL,
    replacement_first_used_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (session_id, old_token_hash),
    CONSTRAINT fk_auth_refresh_rotations_session FOREIGN KEY (session_id)
        REFERENCES auth_sessions (id) ON DELETE CASCADE,
    CONSTRAINT uk_auth_refresh_rotations_request UNIQUE (session_id, request_id),
    CONSTRAINT uk_auth_refresh_rotations_replacement UNIQUE (replacement_token_hash),
    INDEX ix_auth_refresh_rotations_old_hash (old_token_hash)
) ENGINE=InnoDB;
