# AGENTS.md: instructions for AI agents (LudoBackend)

Read this before doing anything in this repository.

## Project
An online backend for an existing offline Ludo app.
- `LudoBackend` (this repository): the server.
- `LudoGame` (separate repository): React Native, Expo, TypeScript app.
Keep the two repositories separate.

## Read first
1. `docs/DECISIONS.md`: approved product and architecture decisions.
2. `docs/GAME_RULES.md`: game rules and parity test cases.
3. `docs/ARCHITECTURE.md`: modules, data model, security, deployment.
4. `docs/REALTIME_PROTOCOL.md`: REST and WebSocket contract.
5. `README.md`: setup and current status.

If a file you need is missing, say so. Do not invent its contents.
If sources disagree: DECISIONS.md decides product behaviour, and the
TypeScript code in LudoGame decides existing rules and bot behaviour.
Report the conflict instead of choosing silently.

## Permission
- Documented does not mean implemented or authorized.
- Start only the task the owner has asked for.
- Ask before adding dependencies, deleting files, changing approved
  decisions, committing, pushing or deploying.
- Never force-push or overwrite the owner's uncommitted work.

## Stack
Java 25, Spring Boot 4.2.x, Maven, MySQL 8.4 LTS, Flyway, REST and plain
JSON WebSocket, Docker. One modular monolith, one instance.

Do not add: Redis, microservices, Kafka, Kubernetes, STOMP, event
sourcing, a job system, Firebase, PostgreSQL or a Node backend.

## Modules
identity, rooms, match, game engine (pure Java: no Spring, database, clock
or network), history and statistics, moderation.

## Rules that must never be broken
- The server alone decides dice, legal moves, timers, bots and results.
- All match changes go through one handler: lock the match row, validate
  command identity/idempotency and current eligibility, validate the state
  version where applicable, apply, save state and events in one transaction,
  then broadcast after commit.
- Every client command has a unique ID and a state version. Duplicate
  commands must be handled idempotently before state-version rejection;
  stale commands are rejected unless an explicitly approved lifecycle
  command (such as "I'm back" or deliberate leave) is evaluated against
  current authoritative eligibility.
- The Java engine and Normal bot must match the TypeScript behaviour,
  with no random noise and ties broken by token order.
- Server-side dice generation must use a cryptographically secure random
  source. The client never supplies or chooses dice outcomes.
- Do not change offline gameplay, rules, timers or statistics.
- Retention periods stay configurable. Legal review is pending.

## Authentication and security
- All external API and realtime traffic uses HTTPS/WSS.
- MySQL must not be publicly reachable.
- Apple-linked account deletion must attempt Apple token revocation using
  a revocable Apple token securely retained from the first Apple sign-in.
  Account deletion must complete even if no usable token is available.
- Refresh-token rotation follows the request-ID retry protocol in
  `docs/DECISIONS.md`; never permit arbitrary old-token reuse.
- WebSocket tickets are single-use, expire after 30 seconds, and are bound
  to the account and session. Authorize room access and seat eligibility
  on every command.
- Admin accounts are not self-registerable. Only the owner provisions or
  revokes admins. Player sign-in never grants admin access. Admin actions
  are audited.
- Never commit or log secrets, tokens or credentials.

## Out of scope for Release 1
Public matchmaking, LAN play, free-text chat, tournaments, rankings,
leaderboards, monetisation, ads, custom avatar uploads, email/password
sign-in, advanced statistics, Apple sign-in on Android.

## Coding and testing
- Inspect existing code before changing it. Keep changes small.
- Add tests with every behaviour change.
- Required test coverage includes TypeScript/Java parity, deterministic
  bot decisions, timer expiry and recovery, concurrent/duplicate/stale
  commands, reconnection and reclaim, refresh-token rotation/retry/reuse,
  WebSocket ticket expiry/replay/binding, authorization, and Flyway
  migrations.
- Inject the clock and dice so timing and game tests are repeatable.
- Use a real MySQL (Testcontainers) for database tests.
- Change the schema only through new Flyway migrations. Never edit an
  applied migration.
- The owner works on Windows: give PowerShell commands.

## Finishing a task
Report what changed, which tests you ran and their actual results, and
what is left. Never claim a test or build passed without running it.
Update the affected documents in the same change.
