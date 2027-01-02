# LudoBackend

**Status: partial Release 1 implementation. Backend is not production-ready.**

LudoBackend is the planned server for the existing offline Ludo mobile app.
The mobile application and backend remain separate repositories.

## Approved direction

- Java 25 LTS and Spring Boot 4.2.x
- Maven and MySQL 8.4 LTS with Flyway migrations
- Modular monolith, initially one application instance
- REST and plain JSON WebSocket
- Docker deployment on one VM in an Indian region
- Separate staging environment and encrypted off-server backups

The server will be authoritative for online dice, legal moves, timers, bots,
match state and results. The existing offline game must remain unchanged.

## Start here

1. Read [`AGENTS.md`](AGENTS.md) before using an AI coding agent.
2. Read [`docs/DECISIONS.md`](docs/DECISIONS.md) for the approved product
   specification and architecture decisions.
3. Read [`docs/GAME_RULES.md`](docs/GAME_RULES.md),
   [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md),
   [`docs/API.md`](docs/API.md) and
   [`docs/REALTIME_PROTOCOL.md`](docs/REALTIME_PROTOCOL.md). These document
   approved rules and the realtime V1 client contract.

## Current state

The product specification and architecture are approved. Legal review
remains pending for retention, age verification and privacy requirements.

Current foundation state:
- Initial Maven/Spring Boot project structure is present.
- Development and production MySQL environment profiles are documented.
- The baseline Spring context test passes without requiring an external database.
- The project now targets Java 25 and Spring Boot 4.2.1, matching the
  approved stack. Java 25.0.3 and Maven 3.10.2 are installed. The shell
  currently selects Java 21 by default; set `JAVA_HOME` to the installed
  JDK 25 before building.
- A pure Java game engine and deterministic Normal bot are implemented with
  focused rule tests.
- Fifteen versioned Flyway migrations cover identity, rooms, matches, encrypted
  refresh retry records, display-name snapshots, moderation audit, realtime
  tickets, persistent abandonment state, rematch offers/acceptances, admin
  role audit, Apple revocation outcomes, account deletion/anonymization, and
  hashed guest account-switch confirmations.
  Migration and Hibernate schema validation run against MySQL 8.4 in
  Testcontainers.
- Guest, provider identity and profile endpoints are implemented. The refresh
  retry response is encrypted with AES-GCM; JWT issuer, audience, signature
  and expiration validation are configured.
- Authenticated Google/Apple guest upgrades preserve account/profile/progress.
  Cross-account provider conflicts use fresh provider proof, explicit
  confirmation and transactional guest deletion; active room/match assignments
  block switching.
- Room readiness/membership and match start/command services use persisted
  participants and authoritative state. Match timers are persisted, recovered
  after restart, and processed with row locks. Match history/statistics and
  player block/report endpoints are implemented.
- Approved plain JSON WebSocket V1 is implemented at `/ws/v1`, with
  authenticated single-use room tickets, room-bound commands, snapshots,
  events, heartbeat/frame limits, and database-backed presence.
- Persistent 60-second disconnect grace, bot takeover/reclaim, deliberate
  leave, and abandonment countdowns are implemented.
- Lobby creator ownership transfers to the earliest-joined connected member
  after 60 seconds of creator disconnection; if none is eligible, the room
  closes and releases active lobby memberships. The deadline is persisted and
  reconnect/transfer changes serialize on the room row.
- Rematches persist the five-minute request window, offer state, participant
  acceptances and command identities. The server serializes request, accept,
  decline and expiry with match/room locks, preserves prior history, and
  creates a fresh match only after connected original participants unanimously
  accept. Each open offer recovers with a fresh 60-second deadline after
  restart.
- Rematch protocol messages, room snapshots and match snapshots are covered by
  MySQL 8.4 Testcontainers tests, including acceptance, decline, lapse,
  restart recovery, duplicate and concurrent commands, and client-version
  compatibility behavior.
- The WebSocket authentication frame accepts optional `appVersion` reporting.
  Rematch request/accept are disabled until `REMATCH_MINIMUM_CLIENT_VERSION`
  is configured to a valid `major.minor.patch` value; existing authentication
  and guest sessions remain compatible.
- Backend CI runs Maven `clean verify` on pushes and pull requests.
- Admin role provisioning is owner-operated through a separate restricted
  database operator using an audited transaction; see
  [`docs/ADMIN_PROVISIONING.md`](docs/ADMIN_PROVISIONING.md). No public or
  application-level admin promotion endpoint exists.
- Authenticated account deletion and the public guest-code deletion path are
  implemented. Apple authorization-code exchange and best-effort refresh-token
  revocation are implemented, but require owner-provided Apple credentials.
- Guest web deletion-code registration remains disabled until
  `ACCOUNT_DELETION_CODE_TTL_SECONDS` is configured; no default expiry is
  selected. Legal retention periods, deletion exceptions, age verification,
  privacy disclosures, and a published support contact remain launch blockers.
- Staging/production deployment workflows and production infrastructure have
  not been implemented.
- Latest complete verification:
  `.\mvnw.cmd test` passed on Java 25:
  **121 tests, 0 failures, 0 errors, 0 skipped**. This includes MySQL 8.4
  Testcontainers migrations and Hibernate mapping validation. Local MySQL
  `ludo_db` authentication was not verified because `DB_PASSWORD` is absent
  from the current process environment.
- `clean verify` was attempted but Maven Clean could not delete the locked
  `target/classes/com/ludo/backend/history` directory. The complete non-clean
  `verify` suite passed; no process was terminated to force cleanup.

Run backend tests from `ludo-backend/`:

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\mvnw.cmd clean verify
```

GitHub Actions workflow: [`.github/workflows/backend-ci.yml`](.github/workflows/backend-ci.yml).
Staging/production deployment automation is not configured until the
production branch, target hosts and deployment entrypoint/secrets are
confirmed.

## Repository boundaries

- `LudoBackend`: planned online backend.
- `LudoGame`: existing React Native, Expo and TypeScript mobile app in a
  separate repository.

The TypeScript implementation is the reference for existing offline game
rules and Normal bot behaviour. Reference commit: `712c96b`.

## Local database setup

The local `dev` profile requires `DB_PASSWORD`, `JWT_SECRET`, and
`SESSION_ENCRYPTION_KEY`. Do not put secret values in source control
or commit `.env` files.

For local development, `DB_URL` and `DB_USERNAME` default to the
local `ludo_db` database and `root`. These defaults are for local
development only.

**Production must never use the MySQL root account.** Create a
dedicated database user with only the privileges required by the
application and Flyway migrations. Supply production credentials
through your deployment environment or secret manager.

Production requires explicitly configured `DB_URL`, `DB_USERNAME`,
`DB_PASSWORD`, `JWT_SECRET`, `SESSION_ENCRYPTION_KEY`, and
`CORS_ALLOWED_ORIGINS` (explicit origins; wildcard origins are rejected),
plus `DB_MIGRATION_USERNAME` and `DB_MIGRATION_PASSWORD` for a separate
schema migration principal. Production MySQL connections require
`sslMode=VERIFY_IDENTITY`; configure the JVM trust store for the database CA.
The JWT issuer/audience, pool size, and CORS origins have defaults and can be
overridden with environment variables. Google and Apple credentials are optional; their sign-in endpoints remain
unavailable until the required provider configuration is supplied.

```powershell
$env:DB_PASSWORD = "<your local MySQL password>"
$env:DB_USERNAME = "root"
$env:DB_URL = "jdbc:mysql://localhost:3306/ludo_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
$env:JWT_SECRET = "<at least 32 random bytes>"
$env:SESSION_ENCRYPTION_KEY = "<base64 of exactly 32 random bytes>"
```

`JWT_ISSUER` and `JWT_AUDIENCE` default to `http://localhost:8080` and
`ludo-mobile`; set them in the process environment only when overriding those
defaults.

`JWT_SECRET` must be at least 32 UTF-8 bytes. `SESSION_ENCRYPTION_KEY` must be
Base64 that decodes to exactly 32 bytes. If encrypted session data already
exists, restore the same encryption key from its secure store; do not generate
a replacement.

Run with the development profile:

```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-25.0.3.9-hotspot"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
Set-Location ludo-backend
.\mvnw.cmd spring-boot:run -Dspring-boot.run.profiles=dev
```

Flyway creates and evolves the schema. Hibernate is configured with `ddl-auto: validate` and must not create or update schema directly.

For a new local database only, generate secret material once. These commands
preserve already-set environment values. Keep both values in a secret manager
for reuse; never commit them:

```powershell
if ([string]::IsNullOrWhiteSpace($env:JWT_SECRET)) {
  $bytes = New-Object byte[] 32
  [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
  $env:JWT_SECRET = [Convert]::ToBase64String($bytes)
}
if ([string]::IsNullOrWhiteSpace($env:SESSION_ENCRYPTION_KEY)) {
  $encryptionBytes = New-Object byte[] 32
  [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($encryptionBytes)
  $env:SESSION_ENCRYPTION_KEY = [Convert]::ToBase64String($encryptionBytes)
}
```

Production also requires the dedicated Flyway migration credentials described
above. `TEST_DATABASE_URL`, `TEST_DATABASE_USERNAME`, and
`TEST_DATABASE_PASSWORD` are optional overrides for the `test` profile.

`REMATCH_MINIMUM_CLIENT_VERSION` is an optional, non-secret compatibility
setting in `major.minor.patch` format. Leave it unset until the first public
Android release version is finalized; rematch requests and acceptances fail
closed while it is unset or invalid. After finalization, configure it through
the process environment or deployment secret/configuration store (not in
source code). Existing WebSocket authentication does not require `appVersion`,
but rematch participants must report a supported version in the authentication
frame.

Apple sign-in and deletion-time revocation additionally require
`APPLE_TEAM_ID`, `APPLE_KEY_ID`, and `APPLE_PRIVATE_KEY_BASE64` alongside
`APPLE_CLIENT_ID`. The private key is Base64-encoded PKCS#8 material and must
be supplied only through a secret manager or process environment. Guest web
deletion requires `ACCOUNT_DELETION_CODE_TTL_SECONDS` as a positive value;
leave it unset until the owner selects the code lifetime.

## Implemented backend surface

- Guest account creation/resume, provider identity and profile management
- JWT access signing/validation, encrypted refresh-token retry rotation and session revoke
- Google and Apple identity-token verification endpoints
- Private room create/join/ready/leave and active membership checks
- MySQL match state, room-derived participants, idempotent commands and event persistence
- Persisted turn deadlines, outage recovery, timeout processing, disconnect grace,
  bot takeover/reclaim, and abandoned-match handling
- Persisted lobby creator-disconnect ownership transfer with reconnect-safe
  room locking and room snapshot updates
- Authenticated plain JSON WebSocket with single-use ticket endpoint,
  room membership enforcement, reconnect snapshots, game events, rate limit,
  and liveness heartbeat
- Server-authoritative pure Java Ludo engine and deterministic Normal bot
- Match history and player statistics endpoints
- Player block/report endpoints and admin report review routes (owner-managed
  audited role provisioning)
- Flyway V1–V15 migrations
- Account deletion with single-use hashed guest verification codes, identity
  cleanup, history/event anonymization, session revocation and Apple token
  revocation attempt recording
- MySQL 8.4 Testcontainers migration and Hibernate mapping coverage
- Docker packaging and CI build verification

Email/password authentication is excluded by the approved decision record.
Public matchmaking, LAN play, free-text chat, monetization and microservices
remain out of scope.

Release 1 is not complete. Automated cleanup/retention, legal privacy/age
requirements, production TLS termination, and general client-version
enforcement for online operations remain pending. Rematch request/accept stay
disabled until the minimum Android version is finalized and configured.
Multi-player live broadcast race and load behavior require further test
coverage. See
[`docs/IMPLEMENTATION_PLAN.md`](docs/IMPLEMENTATION_PLAN.md).
