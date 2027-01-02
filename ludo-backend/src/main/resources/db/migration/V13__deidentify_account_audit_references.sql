ALTER TABLE moderation_reports
    MODIFY COLUMN reporter_account_id CHAR(36) NULL,
    MODIFY COLUMN reported_account_id CHAR(36) NULL;

ALTER TABLE admin_role_audit
    MODIFY COLUMN account_id CHAR(36) NULL;
