CREATE TABLE accounts (
    id CHAR(36) NOT NULL,
    account_kind VARCHAR(16) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    deleted_at TIMESTAMP(6) NULL,
    PRIMARY KEY (id),
    CONSTRAINT chk_accounts_kind CHECK (account_kind IN ('GUEST', 'REGISTERED'))
) ENGINE=InnoDB;

CREATE TABLE provider_identities (
    id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    provider VARCHAR(16) NOT NULL,
    provider_subject VARCHAR(255) NULL,
    device_binding_hash BINARY(32) NULL,
    apple_revocation_token_ciphertext VARBINARY(4096) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT fk_provider_identities_account FOREIGN KEY (account_id)
        REFERENCES accounts (id) ON DELETE CASCADE,
    CONSTRAINT uk_provider_identity_subject UNIQUE (provider, provider_subject),
    CONSTRAINT uk_provider_identity_device UNIQUE (provider, device_binding_hash),
    CONSTRAINT chk_provider_identity_provider CHECK (provider IN ('GUEST', 'GOOGLE', 'APPLE')),
    CONSTRAINT chk_provider_identity_subject CHECK (
        (provider = 'GUEST' AND provider_subject IS NULL AND device_binding_hash IS NOT NULL)
        OR (provider <> 'GUEST' AND provider_subject IS NOT NULL AND device_binding_hash IS NULL)
    ),
    CONSTRAINT chk_apple_revocation_token CHECK (
        apple_revocation_token_ciphertext IS NULL OR provider = 'APPLE'
    ),
    INDEX ix_provider_identities_account (account_id)
) ENGINE=InnoDB;

CREATE TABLE player_profiles (
    account_id CHAR(36) NOT NULL,
    display_name VARCHAR(20) NOT NULL,
    avatar_code VARCHAR(64) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (account_id),
    CONSTRAINT fk_player_profiles_account FOREIGN KEY (account_id)
        REFERENCES accounts (id) ON DELETE CASCADE,
    CONSTRAINT chk_player_profiles_name_length CHECK (CHAR_LENGTH(display_name) BETWEEN 3 AND 20)
) ENGINE=InnoDB;

CREATE TABLE auth_sessions (
    id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    refresh_token_hash BINARY(32) NOT NULL,
    rotated_from_token_hash BINARY(32) NULL,
    rotation_request_id CHAR(36) NULL,
    rotation_response_ciphertext VARBINARY(8192) NULL,
    replacement_first_used_at TIMESTAMP(6) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    last_used_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    revoked_at TIMESTAMP(6) NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_auth_sessions_account FOREIGN KEY (account_id)
        REFERENCES accounts (id) ON DELETE CASCADE,
    CONSTRAINT uk_auth_sessions_refresh_token UNIQUE (refresh_token_hash),
    INDEX ix_auth_sessions_account_active (account_id, revoked_at),
    INDEX ix_auth_sessions_rotated_from (rotated_from_token_hash)
) ENGINE=InnoDB;

CREATE TABLE account_deletion_codes (
    id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    verification_code_hash BINARY(32) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at TIMESTAMP(6) NOT NULL,
    consumed_at TIMESTAMP(6) NULL,
    PRIMARY KEY (id),
    CONSTRAINT fk_account_deletion_codes_account FOREIGN KEY (account_id)
        REFERENCES accounts (id) ON DELETE CASCADE,
    CONSTRAINT uk_account_deletion_code_hash UNIQUE (verification_code_hash),
    INDEX ix_account_deletion_codes_account (account_id, consumed_at, expires_at)
) ENGINE=InnoDB;

CREATE TABLE account_roles (
    account_id CHAR(36) NOT NULL,
    role_code VARCHAR(16) NOT NULL,
    granted_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    revoked_at TIMESTAMP(6) NULL,
    PRIMARY KEY (account_id, role_code),
    CONSTRAINT fk_account_roles_account FOREIGN KEY (account_id)
        REFERENCES accounts (id) ON DELETE CASCADE,
    CONSTRAINT chk_account_roles_code CHECK (role_code IN ('ADMIN')),
    INDEX ix_account_roles_active (role_code, revoked_at)
) ENGINE=InnoDB;
