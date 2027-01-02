CREATE TABLE admin_role_audit (
    id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    role_code VARCHAR(16) NOT NULL,
    action_code VARCHAR(16) NOT NULL,
    operator_identity VARCHAR(255) NOT NULL,
    reason VARCHAR(500) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT chk_admin_role_audit_role CHECK (role_code = 'ADMIN'),
    CONSTRAINT chk_admin_role_audit_action CHECK (action_code IN ('GRANTED', 'REVOKED')),
    INDEX ix_admin_role_audit_account (account_id, created_at),
    INDEX ix_admin_role_audit_created (created_at)
) ENGINE=InnoDB;
