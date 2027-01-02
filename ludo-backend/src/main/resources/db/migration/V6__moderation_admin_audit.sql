CREATE TABLE moderation_admin_audit (
    id CHAR(36) NOT NULL,
    admin_account_id CHAR(36) NOT NULL,
    action_code VARCHAR(32) NOT NULL,
    target_report_id CHAR(36) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (id),
    CONSTRAINT fk_moderation_admin_audit_account FOREIGN KEY (admin_account_id) REFERENCES accounts (id),
    CONSTRAINT fk_moderation_admin_audit_report FOREIGN KEY (target_report_id) REFERENCES moderation_reports (id),
    INDEX ix_moderation_admin_audit_created (created_at)
) ENGINE=InnoDB;
