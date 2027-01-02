# Backend Implementation Plan

## Phase 1 - Inspection findings

- The approved product and architecture decisions are in `DECISIONS.md`.
- The implementation baseline is only the Spring Initializr application and context test.
- `GAME_RULES.md`, `ARCHITECTURE.md`, and `REALTIME_PROTOCOL.md` were reconstructed
  from approved decisions and TypeScript source where applicable. Some REST
  details and physical schema choices remain implementation-specific.
- The approved stack in `DECISIONS.md` and `AGENTS.md` is Java 25, Spring Boot 4.2.x,
  MySQL 8.4, Flyway, Maven, REST and plain JSON WebSocket.
- The initial project used Java 21 and Spring Boot 4.0.11. Java 25.0.3 is
  installed and Java 25 compilation was verified; Maven Central publishes
  Spring Boot 4.2.1 in the approved 4.2 line.
- The project now targets Java 25 and Spring Boot 4.2.1. Maven 3.10.2 remains
  unchanged. The shell default still selects Java 21, so builds must set
  `JAVA_HOME` to JDK 25.
- The original baseline test failed without datasource and Flyway configuration;
  its context test is now isolated from the database.
- The repository's `ludo-backend/` directory is currently untracked in Git.

## Phase 2 - Foundation

1. Use explicit dev and prod MySQL configuration and environment variables.
2. Keep secrets out of source control.
3. Restore a passing context test without requiring an external database.
4. Align Java and Spring Boot versions with the approved stack after verifying compatibility.
5. Add an initial Flyway migration and MySQL-backed integration test baseline.

Foundation status:
- Development and production Spring profiles and `.env.example` have been added.
- The baseline context test has been isolated from an external datasource.
- Maven now targets Java 25 and Spring Boot 4.2.1, matching the approved
  stack. A clean main/test compilation succeeded with JDK 25.0.3.
- Added approved OAuth2 resource-server support and Testcontainers MySQL/JUnit
  dependencies after user approval.
- Added eight versioned migrations and MySQL 8.4 Testcontainers migration and
  Hibernate schema-validation tests. Docker is available in the current
  environment; the full verification outcome is recorded below.
- Default HTTP security is deny-all except Actuator health; generated
  development password auto-configuration is disabled.

## Phase 3 - Business implementation

1. Create pure-Java game-engine modules and TypeScript parity tests. (Engine
   implemented; 9 engine tests and the 51-test TypeScript reference suite pass.)
2. Add identity, guest, profile, rooms, match, history, statistics and moderation modules.
3. Implement REST and plain JSON WebSocket contracts.
4. Implement one central match handler with locking, idempotency and state versions.
5. Add timer, reconnection, reclaim and bot-takeover processing.

Progress:
- Implemented pure Java board/game state, move generation, roll/pass/move
  transitions, capture and win handling, and deterministic Normal bot selection.
- Implemented guest/provider identity, profiles, room membership/readiness,
  match commands, persisted timeout processing, history/statistics, and
  player block/report endpoints.
- Plain JSON WebSocket V1 is approved and implemented. The current verification
  results and remaining work are recorded in the continuation checkpoint below.

## Phase 4 - Quality assurance

1. Add unit, controller, authorization and MySQL Testcontainers integration tests.
2. Test duplicate, stale, concurrent and lifecycle commands.
3. Test refresh-token rotation and WebSocket ticket security.
4. Run `.\mvnw.cmd clean verify`.

## Phase 5 - DevOps

1. Add Docker packaging.
2. Backend CI workflow is configured for all pushes and pull requests.
3. Add staging and production deployment automation only after the production
   branch, target host, and deployment entrypoint/secrets are confirmed.
4. Document secrets, health checks, backups and rollback.
5. Do not deploy or create OCI resources.

## Phase 6 - Audit

1. Verify excluded features remain absent.
2. Verify legal-review blockers are documented.
3. Verify build, tests and security behavior.

## Earlier continuation checkpoint (superseded below) — January 1, 2027

### Verified in this continuation

- Added V3 refresh-rotation history migration without editing V1 or V2.
- Added authenticated refresh retry response encryption using AES-256-GCM;
  retries are tied to the old token, session and request ID, and other reuse
  revokes the session.
- JWT configuration no longer has a hardcoded signing-key fallback. Validation
  checks HS256 signature, configured issuer, audience and standard time claims.
- Google and Apple provider JWT decoding now uses provider JWK Set URLs and
  issuer/audience/time validation.
- Added MySQL 8.4 Testcontainers JPA startup validation; V1–V3 migrate and
  Hibernate `ddl-auto=validate` succeeds.
- Added AES-GCM integrity/key-length tests and JWT issuer/audience/expiry tests.
- Docker daemon is available. The local MySQL port is reachable, but
  `DB_PASSWORD` is not present in the current process environment, so local
  `ludo_db` authentication has not been attempted.
- The owner authorized a realtime contract proposal only. The approved docs
  prohibit STOMP and require plain JSON WebSocket. A proposal is saved at
  `docs/REALTIME_PROTOCOL_PROPOSAL_V1.md`; realtime code is not authorized
  until the wire contract is approved.

### Still incomplete

- Persistent timer processing, disconnected-player takeover/reclaim,
  abandonment, result attribution and rematches.
- WebSocket ticketing, connection lifecycle and broadcast after commit.
- Complete room membership, readiness, seat assignment and one-active-room
  enforcement; match start still needs to be tied to authoritative room
  membership rather than client-supplied account IDs.
- Match event/history/statistics APIs, blocking/reporting and protected
  moderation workflow.
- Apple authorization-code exchange, encrypted revocation-token storage from
  first sign-in and deletion-time revocation attempt.
- Account deletion, provider-link upgrade flow and app-version compatibility.
- Actual `ludo_db` integration because the shell has no database password.

No claim of complete Release 1 functionality is made.

## Current continuation checkpoint — January 1, 2027

### Implemented

- V1–V8 Flyway migrations; V1/V2 were preserved. Added encrypted refresh
  retry history, room membership constraints, display-name snapshots,
  moderation audit, realtime connection tickets and persistent abandonment
  deadlines.
- JWT/provider validation, guest/provider identity, profiles, rooms,
  room-derived match participants, idempotent commands, authoritative game
  engine, MySQL match events, history/statistics and moderation APIs.
- Persistent turn timers, restart recovery, 60-second reconnect grace,
  bot takeover/reclaim, deliberate leave and match abandonment with no
  individual results/stat updates.
- Owner-approved plain JSON WebSocket V1 at `/ws/v1`: authenticated
  single-use room tickets, room-bound snapshots and commands, presence,
  game/lifecycle broadcasts, frame/rate limits and heartbeat. STOMP was not
  introduced.
- Local server integration tests exercise JWT ticket issuance, WebSocket
  authentication, replay rejection and unauthorized room commands.
- `.\mvnw.cmd verify` passed on Java 25: **22 tests passed; 0 failures,
  0 errors, 0 skipped**, including MySQL 8.4 Testcontainers migrations,
  schema validation, two-player socket presence and room authorization.
- `clean verify` was attempted but Maven Clean could not delete
  `target/classes/history` while VS Code Java processes held files there.
  The full non-clean `verify` completed successfully.
- MySQL 8.4 Testcontainers and Hibernate schema validation remain enabled.

### Remaining work and blockers

- Rematch offers/acceptance and associated room lifecycle are incomplete.
- Admin role provisioning, account deletion, Apple authorization-code
  exchange/revocation and client-version enforcement are incomplete.
- Automated retention/cleanup, production TLS termination, live multi-player
  broadcast race/load coverage and additional concurrent socket tests remain.
- Local MySQL port is reachable, but `DB_PASSWORD` is absent from the current
  shell, so `ludo_db` login/migration was not attempted. Testcontainers is the
  verified MySQL environment.
- Release 1 is not complete or production-ready. No deployment, resource
  creation, GitHub push, or `LudoGame` modification occurred.

## Previous continuation checkpoint — January 2, 2027

### Implemented and verified

- Added V9 to persist room-member disconnect timestamps without modifying
  existing migrations.
- Lobby creator ownership now transfers after 60 seconds to the
  earliest-joined connected member, or closes the room if no eligible member
  exists. Closing also releases active lobby memberships. Reconnect, leave
  and timeout processing serialize on the room row; room snapshots are
  broadcast after a transfer commits.
- Application recovery starts a fresh disconnect interval for room members
  that were still marked connected when the process stopped.
- MySQL 8.4 Testcontainers verifies transfer ordering, the 60-second
  threshold, reconnect cancellation, no-eligible closure, match exclusion,
  concurrent reconnect/transfer, and the V9 column.
- Focused persistence/migration tests passed: **15 tests, 0 failures,
  0 errors, 0 skipped**.
- `.\mvnw.cmd verify` passed on Java 25: **39 tests, 0 failures, 0 errors,
  0 skipped**.

### Remaining work and blockers at that checkpoint

- Rematch offers, accept/decline/lapse handling, room closure and new-match
  creation remained incomplete at this checkpoint.
- Other outstanding Release 1 blockers remain as listed above.

## Rematch implementation checkpoint

### Implemented and verified

- Added V10 for persistent rematch offers, participant acceptance, command
  idempotency, and the room rematch-request deadline. Existing migrations were
  not modified.
- Added authenticated `/ws/v1` rematch request, accept and decline handling,
  version compatibility checks, `rematchOffer` room snapshot state, and
  rematch lifecycle notifications. A successful unanimous acceptance creates
  one fresh match with the original eligible participants and seat arrangement;
  the completed match and its history remain unchanged.
- Offer actions and expiry serialize with match/room locks. Expired offers are
  recovered and lapsed after restart. Requests and acceptances fail closed
  until `REMATCH_MINIMUM_CLIENT_VERSION` is set to a valid version.
- MySQL 8.4 Testcontainers coverage includes acceptance, decline, the
  60-second expiry boundary, disconnected/reconnected participants, duplicate
  and concurrent actions, restart recovery, single-match creation, history
  preservation, fresh game state, snapshots/events and version compatibility.
- Focused context/security regression tests passed: **6 tests, 0 failures,
  0 errors, 0 skipped**.
- `.\mvnw.cmd --batch-mode --no-transfer-progress verify` passed on Java 25:
  **55 tests, 0 failures, 0 errors, 0 skipped**, including MySQL 8.4
  Testcontainers migrations and Hibernate mapping validation.
- `clean verify` was attempted, but Maven Clean could not delete the locked
  `target/classes/com/ludo/backend/history` directory. Non-clean full
  verification passed; no unrelated process was terminated.

### Remaining work and blockers

- Release 1 remains incomplete: admin role provisioning, account deletion,
  Apple authorization-code exchange/revocation, automated retention/cleanup,
  production TLS termination, and broader live multi-player broadcast
  race/load coverage remain outstanding.
- Local `ludo_db` authentication was not attempted because `DB_PASSWORD` is
  absent from the current process environment. MySQL 8.4 Testcontainers is
  the verified database environment.
- No frontend, deployment, OCI resource, GitHub workflow, commit or push
  changes were made.

## Current repository audit verification — January 2, 2027

- Protected authentication routes are explicit; session revocation is no
  longer exposed by the public auth-route matcher. JWT requests and each
  WebSocket command verify that the underlying account session remains active.
- Admin authorities are resolved from the active `account_roles` record for
  each authenticated request, so the existing admin-only report routes
  authorize provisioned admins and deny ordinary accounts. Concurrent refresh
  requests lock by the current refresh-token hash, allowing an identical retry
  to return the original rotation response without attempting a second write.
- Production CORS requires explicit non-wildcard origins. Root ignore rules
  cover local environment files, private-key files, logs and temporary files.
- Lobby expiration is enforced on ready/leave activity, creator-transfer
  processing and match start, so an expired lobby cannot be revived or started
  before the scheduler runs. Creator-transfer processing closes and broadcasts
  an expired lobby instead of transferring ownership.
- Moderation reports reject blank target IDs and verify that the target is an
  existing, non-deleted account before attempting insertion.
- Focused security and persistence tests passed: **45 tests, 0 failures,
  0 errors, 0 skipped**.
- `.\mvnw.cmd --batch-mode --no-transfer-progress verify` passed with JDK 25:
  **103 tests, 0 failures, 0 errors, 0 skipped**, including MySQL 8.4
  Testcontainers migrations and Hibernate schema validation.
- The default shell Java was JDK 21; verification was run with the installed
  JDK 25. Local `ludo_db` authentication was not verified because
  `DB_PASSWORD` was unavailable. The GitHub Security Advisories query for all
  171 resolved Maven coordinates completed without findings or failed batches.

## Account lifecycle and production-readiness audit — January 2, 2027

### Implemented in this continuation

- Added owner-operated admin role grant/revoke procedures with V11 audit
  evidence. Runtime application credentials must not write admin roles or
  their audit table; no public promotion endpoint was introduced.
- Added V12–V15 without changing V1–V11. MySQL 8.4 validates all 15
  migrations and Hibernate schema mappings.
- Implemented MySQL-backed guest-to-provider upgrades and explicit
  provider-confirmed account switches with hashed, expiring challenges.
- Implemented authenticated self-deletion and the public guest verification
  code path. Codes are SHA-256 hashed, single-use, time-bounded by the
  required configuration, and delete retries/concurrent submissions are safe.
- Account deletion revokes sessions/tickets, removes profile/provider data,
  follows existing room/match departure rules, and anonymizes retained
  history, player names, event payloads, and report/audit account references.
- Implemented Apple authorization-code exchange and ES256 client-secret
  signing, validates the exchanged identity token/subject and a supplied
  nonce, encrypts the revocable refresh token, and records best-effort
  revocation outcomes without tokens.
- Production configuration now requires separate runtime and Flyway database
  identities and enforces MySQL TLS certificate/hostname verification.
- Focused MySQL/Apple tests passed: **12 tests, 0 failures, 0 errors,
  0 skipped**. The subsequent full verification passed with 103 tests, and the
  complete Maven dependency advisory scan returned no findings.

### Remaining launch blockers

- Legal review must set data-retention periods, deletion exceptions, privacy
  disclosures and age-verification requirements. No retention schedule was
  invented or implemented.
- `ACCOUNT_DELETION_CODE_TTL_SECONDS` and production Apple credentials must be
  supplied by the owner through configuration/secret management. A published
  support contact for guests who lost their device is still needed.
- The approved separate admin authentication requirement has no specified
  protocol yet; role grants are owner-controlled, but a distinct admin login
  flow cannot be safely invented in this audit.
- Production database CA trust, live `ludo_db` authentication, production
  TLS termination, and external GitHub Advisory queries remain unverified.
