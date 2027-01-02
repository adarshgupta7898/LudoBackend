# Backend Architecture

This document transcribes approved decisions from `DECISIONS.md`, principally
sections 19–29 and 36–51. It is not approval for infrastructure changes or
for undocumented product behavior.

## Approved style and stack

- One modular monolith and one application instance for Release 1.
- Java 25, Spring Boot 4.2.x, Maven and MySQL 8.4 with Flyway.
- REST for request/response operations; plain JSON WebSocket for realtime.
- Docker on one VM in an Indian region, with a separate staging environment.
- No Redis, microservices, Kafka, STOMP, event sourcing or job system.

The installed Java 25.0.3 toolchain and Spring Boot 4.2.1 are now configured
in Maven to match the approved stack. The shell's default Java remains 21, so
local builds must select the installed JDK 25 explicitly.

## Logical modules

Approved modules:

1. Identity: guest/provider identity, sessions, refresh rotation and account
   lifecycle.
2. Rooms: private room lifecycle, invitation tokens, membership, seat
   assignment, readiness and lobby expiry.
3. Match: one authoritative command handler, timers, lifecycle, persistence
   and post-commit broadcasts.
4. Game engine: pure Java rules and deterministic Normal bot; no Spring,
   database, clock or network dependency.
5. History and statistics: match results, event history and the approved
   `played`, `won` and `lost` counts.
6. Moderation: reports, blocks and protected admin review.

## State and command processing

The persistence approach is current state plus an event log, not full event
sourcing. Current match state, participants, room, deadlines, player status,
results, history/statistics and relevant moderation/account records are
persisted in MySQL.

Every client command has a unique ID and state version. The one match handler
must check idempotency before stale-version rejection, lock the match row,
validate current eligibility and state, apply the server-authoritative
transition, persist state and events in one transaction, then broadcast only
after commit. “I'm back” and deliberate leave use current authoritative
eligibility even if the client's version is old.

Dice are generated on the server with a cryptographically secure source.
Clients never submit dice, token positions, results or timer outcomes.
Timers are persisted in MySQL and must be safe against duplicate/stale
execution and recoverable after restart.

Lobby creator-disconnection deadlines are persisted with room membership.
Reconnect, creator departure and timeout ownership transfer serialize on the
room row; changed ownership is broadcast through the existing room snapshot
after commit.

Rematch request windows, offers, per-player acceptances and command identities
are persisted in MySQL. Rematch commands lock the completed match before the
room, then serialize offer changes, room closure and fresh-match creation in
one transaction. A unique active-room key prevents overlapping offers.
Broadcasts occur after commit. On application recovery, each open offer gets
a fresh 60-second acceptance deadline; the post-match five-minute request
deadline is not extended. A successful rematch creates a separate match and
participant rows, leaving the completed match and its history intact.

The authenticated WebSocket frame can report an optional numeric
`major.minor.patch` app version. `REMATCH_MINIMUM_CLIENT_VERSION` controls
rematch compatibility; an unset or invalid minimum disables rematch request
and acceptance without interrupting existing WebSocket authentication.

## Security boundaries

- External REST is HTTPS; realtime is WSS; MySQL is not publicly reachable.
- WebSocket tickets are single-use, expire after 30 seconds and bind account
  and session. Authorize room access and seat eligibility on every command.
- A new authenticated socket for an account replaces its previous command
  connection without changing the authentication session or match seat.
- Admins are owner-provisioned, separate from player identity, and audited.
- Never log credentials, tokens or secrets.
- Retention remains configurable pending legal review.

## Initial identity schema and remaining data-model detail

The first Flyway migration defines accounts, provider identities, profiles,
auth sessions, one-time account-deletion codes and owner-managed admin roles.
It hashes guest device bindings and refresh tokens and reserves ciphertext
storage for the approved refresh-retry response and Apple revocation token.
It contains no credentials in source.

Guest creation and resumption serialize requests by the normalized device
binding through transaction commit in the single application instance. The
database's unique provider/device constraint remains in place as a final
duplicate-binding safeguard.

Account deletion is an identity-lifecycle transaction. It leaves a
non-personal tombstone for foreign-key and active-match continuity, removes
profile/provider/session data, anonymizes history and event payloads, and
records Apple revocation outcomes without retaining tokens. An active match
seat becomes a deliberate bot-controlled leave; a lobby departure follows the
existing creator-transfer/closure path. Guest web deletion uses a hashed,
single-use code whose expiry must be configured; the unset value fails closed.
Retention schedules and legally required exceptions are not implemented until
the pending legal policy is approved.

The approved record names the kinds of data to persist and required
relationships at a conceptual level, but legal retention schedules,
deletion exceptions, privacy disclosures, age-verification and provider key
management operations remain launch blockers. Flyway migrations V1–V15 and
Hibernate schema validation have been executed against MySQL 8.4
Testcontainers. The local `ludo_db` login remains unverified because its
password is not available in the environment.

