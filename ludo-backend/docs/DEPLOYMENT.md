# Oracle Cloud deployment preparation

No deployment is performed by this repository automation.

## Always Free constraints

Use only the owner's existing Oracle Cloud account and Always Free resources. Do not create or delete infrastructure automatically.

## Required GitHub Secrets

- `DB_URL`
- `DB_USERNAME`
- `DB_PASSWORD`
- `DB_MIGRATION_USERNAME`
- `DB_MIGRATION_PASSWORD`
- `JWT_SECRET`
- `SESSION_ENCRYPTION_KEY`
- `APPLE_CLIENT_ID` (when enabling Apple sign-in)
- `APPLE_TEAM_ID` (when enabling Apple sign-in)
- `APPLE_KEY_ID` (when enabling Apple sign-in)
- `APPLE_PRIVATE_KEY_BASE64` (when enabling Apple sign-in; secret-manager only)
- `ACCOUNT_DELETION_CODE_TTL_SECONDS` (required to enable guest web deletion)
- Oracle VM SSH key and host details when deployment approval is granted

Use GitHub Actions secrets or environment variables. Never store credentials in source files or logs.

`JWT_ISSUER` and `JWT_AUDIENCE` are optional overrides; defaults are provided
by the application. `CORS_ALLOWED_ORIGINS` is required in production and must
contain explicit origins (not `*`). `GOOGLE_CLIENT_ID` and `APPLE_CLIENT_ID`
are optional; provider sign-in requires the corresponding client ID to be set.
`DB_MAX_POOL_SIZE` is optional.

Production uses separate MySQL identities: `DB_USERNAME`/`DB_PASSWORD` are
the least-privileged runtime account, while the required migration account
uses `DB_MIGRATION_USERNAME`/`DB_MIGRATION_PASSWORD` and only needs schema
migration privileges. The production datasource requires MySQL TLS with
certificate and hostname verification (`sslMode=VERIFY_IDENTITY`); configure
the JVM trust store for the database CA as required by the chosen host.

Apple token exchange/revocation additionally requires the Apple team/key
identifiers and Base64-encoded PKCS#8 private key. The app code must not
contain Apple credentials. Guest deletion-code registration returns 503 until
the code TTL is configured as a positive integer number of seconds.
The service does not choose a default expiry when the setting is absent.

## Production runtime

Run the Spring Boot JAR or Docker image with `SPRING_PROFILES_ACTIVE=prod`. Configure HTTPS/WSS externally, keep MySQL unreachable from the public internet, and enable database backups.

The deployment workflow is deliberately not configured until the production branch, target host and SSH/deployment entrypoint are confirmed.
