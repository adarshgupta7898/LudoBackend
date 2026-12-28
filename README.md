# LudoBackend

**Status: planning and documentation. Backend implementation has not been
authorized and this repository is not production-ready.**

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
3. Read `docs/GAME_RULES.md`, `docs/ARCHITECTURE.md` and
   `docs/REALTIME_PROTOCOL.md` when they are created. If a referenced
   document is absent, do not assume its contents.

## Current state

The product specification and architecture are approved. Legal review
remains pending for retention, age verification and privacy requirements.
Implementation is **not yet authorized**.

No claim is made that backend features, APIs, database migrations, tests,
deployment or production operations have been implemented.

## Repository boundaries

- `LudoBackend`: planned online backend.
- `LudoGame`: existing React Native, Expo and TypeScript mobile app in a
  separate repository.

The TypeScript implementation is the reference for existing offline game
rules and Normal bot behaviour. Reference commit: `712c96b`.
