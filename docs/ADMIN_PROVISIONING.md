# Owner-operated administrator provisioning

Admin roles are not granted by registration, sign-in, guest-account, or public
HTTP endpoints. Only the owner (or an explicitly authorized database operator
acting for the owner) may grant or revoke an admin role.

## Database permissions

The production application database account needs `SELECT` access to
`account_roles` so authorization can be evaluated against the current role on
each HTTP request. It must not have `INSERT`, `UPDATE`, or `DELETE` access to
that table. Use a separate, restricted database-operations account for role
changes. Do not use MySQL `root` for the application.

## Grant or re-grant a role

Connect through the approved private database administration path using a
separate owner-authorized account. Verify the target account ID from a trusted
source. In that same database session, set an operator identity and reason.
Record the role change in `admin_role_audit` in the same transaction.

For an account with no existing `ADMIN` row:

```sql
SET @ludo_admin_operator = 'owner-approved operator or ticket reference';
SET @ludo_admin_reason = 'Approved admin provisioning request';
START TRANSACTION;
INSERT INTO account_roles (account_id, role_code, granted_at, revoked_at)
VALUES ('<verified-account-uuid>', 'ADMIN', CURRENT_TIMESTAMP(6), NULL);
INSERT INTO admin_role_audit
    (id, account_id, role_code, action_code, operator_identity, reason)
VALUES (UUID(), '<verified-account-uuid>', 'ADMIN', 'GRANTED',
        @ludo_admin_operator, @ludo_admin_reason);
COMMIT;
SET @ludo_admin_operator = NULL;
SET @ludo_admin_reason = NULL;
```

For a previously revoked row, use this instead of `INSERT`:

```sql
SET @ludo_admin_operator = 'owner-approved operator or ticket reference';
SET @ludo_admin_reason = 'Approved admin re-provisioning request';
START TRANSACTION;
UPDATE account_roles
SET revoked_at = NULL
WHERE account_id = '<verified-account-uuid>'
  AND role_code = 'ADMIN'
  AND revoked_at IS NOT NULL;
INSERT INTO admin_role_audit
    (id, account_id, role_code, action_code, operator_identity, reason)
SELECT UUID(), '<verified-account-uuid>', 'ADMIN', 'GRANTED',
       @ludo_admin_operator, @ludo_admin_reason
WHERE ROW_COUNT() = 1;
COMMIT;
SET @ludo_admin_operator = NULL;
SET @ludo_admin_reason = NULL;
```

## Revoke a role

```sql
SET @ludo_admin_operator = 'owner-approved operator or ticket reference';
SET @ludo_admin_reason = 'Approved admin revocation request';
START TRANSACTION;
UPDATE account_roles
SET revoked_at = CURRENT_TIMESTAMP(6)
WHERE account_id = '<verified-account-uuid>'
  AND role_code = 'ADMIN'
  AND revoked_at IS NULL;
INSERT INTO admin_role_audit
    (id, account_id, role_code, action_code, operator_identity, reason)
SELECT UUID(), '<verified-account-uuid>', 'ADMIN', 'REVOKED',
       @ludo_admin_operator, @ludo_admin_reason
WHERE ROW_COUNT() = 1;
COMMIT;
SET @ludo_admin_operator = NULL;
SET @ludo_admin_reason = NULL;
```

Use `ROLLBACK` instead of `COMMIT` if verification fails. Do not place database
passwords in these examples, source files, command history, or tickets. Review
`admin_role_audit` after the operation. Role revocation takes effect on the
next authenticated HTTP request; authorization does not rely on a role cached
in a JWT. No bootstrap admin, default role, self-promotion route, or embedded
credential is provided.

Production migration credentials must be able to create the audit table. Keep
the Flyway migration identity separate from the runtime account where the
deployment platform permits it. The runtime account must not have write access
to `account_roles` or `admin_role_audit`; only the owner-authorized operator
follows this transaction procedure.
