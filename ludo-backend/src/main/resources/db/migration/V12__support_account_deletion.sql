ALTER TABLE match_history
    DROP FOREIGN KEY fk_match_history_account,
    DROP PRIMARY KEY,
    ADD COLUMN history_id BIGINT UNSIGNED NOT NULL AUTO_INCREMENT FIRST,
    MODIFY COLUMN account_id CHAR(36) NULL,
    ADD PRIMARY KEY (history_id),
    ADD CONSTRAINT fk_match_history_account_deidentified FOREIGN KEY (account_id)
        REFERENCES accounts (id) ON DELETE SET NULL,
    ADD UNIQUE INDEX uk_match_history_match_account (match_id, account_id);

CREATE TABLE provider_revocation_attempts (
    id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    provider VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    failure_code VARCHAR(64) NULL,
    attempted_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT chk_provider_revocation_provider CHECK (provider = 'APPLE'),
    CONSTRAINT chk_provider_revocation_status
        CHECK (status IN ('SUCCEEDED', 'FAILED', 'UNAVAILABLE', 'NO_TOKEN')),
    INDEX ix_provider_revocation_account (account_id, attempted_at)
) ENGINE=InnoDB;
