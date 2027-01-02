# Release 1 API and WebSocket Integration Audit

Audit date: 2027-01-02

## Executive summary

Overall status: **PASS WITH ISSUES**.

The implemented REST and WebSocket backend is suitable for a first mobile integration in most Release 1 flows. Authentication, JWT/session validation, private-room membership, server-authoritative match commands, WebSocket tickets, reconnect/recovery, rematches, history, blocking/reporting and account deletion are represented in source and MySQL 8.4 Testcontainers coverage.

The following approved flows or operational gates remain incomplete:

- The approved age-check/failed-age-retry policy is not implemented in the guest endpoint and remains a legal-launch blocker.
- The REST match-command payload is not documented consistently with the WebSocket envelope.
- Broad multi-player live broadcast/load behavior remains less covered than lifecycle and persistence behavior.

## REST endpoint inventory

| Method | Path | Auth | Request | Response | Purpose | Coverage |
|---|---|---|---|---|---|---|
| POST | `/api/v1/auth/guest` | No | `deviceId`, optional `displayName` | `SessionResponse` | Create or resume guest | HTTP, persistence, concurrency, restart |
| POST | `/api/v1/auth/refresh` | No | `refreshToken`, UUID `requestId` | `SessionResponse` | Rotate refresh token | Concurrent retry and reuse service coverage |
| POST | `/api/v1/auth/sessions/revoke` | JWT | `sessionId` | 204 | Revoke one session | Security integration |
| POST | `/api/v1/auth/google` | No | `identityToken`, optional platform fields | `SessionResponse` | Google sign-in | Unit/integration provider coverage partial |
| POST | `/api/v1/auth/apple` | No | identity token, platform, authorization code, optional nonce | `SessionResponse` | Apple sign-in | OAuth unit and identity service coverage |
| POST | `/api/v1/auth/upgrade/google` | Guest JWT | `identityToken` | Linked response or 409 confirmation challenge | Link Google identity to current guest or initiate explicit switch | MySQL persistence and HTTP integration |
| POST | `/api/v1/auth/upgrade/apple` | Guest JWT | identity token, iOS platform, authorization code, optional nonce | Linked response or 409 confirmation challenge | Link Apple identity to current guest or initiate explicit switch | MySQL persistence and HTTP integration |
| POST | `/api/v1/auth/account-switch/confirm/google` | Original guest JWT | confirmation token, fresh identity token, `confirmed:true` | Target `SessionResponse` or structured error | Confirm switch with fresh Google proof | MySQL transactional integration |
| POST | `/api/v1/auth/account-switch/confirm/apple` | Original guest JWT | confirmation token, fresh Apple identity token/code, `confirmed:true` | Target `SessionResponse` or structured error | Confirm switch with fresh Apple proof | MySQL transactional integration |
| POST | `/api/v1/auth/account-switch/cancel` | Guest JWT | No body | 204 | Cancel the caller's guest-account pending switches | MySQL persistence coverage |
| GET | `/api/v1/profile` | JWT | None | `ProfileResponse` | Read own profile | Security/profile implementation |
| PUT | `/api/v1/profile` | JWT | `displayName`, `avatarCode` | `ProfileResponse` | Update own profile | Not broadly HTTP-tested |
| POST | `/api/v1/account-deletion/verification-code` | JWT guest | `code` | 201/no body | Register guest deletion code | Persistence/security integration |
| DELETE | `/api/v1/account-deletion` | JWT | None | 204 | Delete own account | Lobby/match deletion integration |
| GET | `/api/v1/web/account-deletion` | No | None | HTML | Public deletion page | HTTP integration |
| POST | `/api/v1/web/account-deletion` | No | form `code` | Generic HTML | Consume deletion code | HTTP integration |
| POST | `/api/v1/rooms` | JWT | No body | `RoomResponse` | Create private lobby | Persistence integration |
| POST | `/api/v1/rooms/join` | JWT | `code`, `invitationToken` | `RoomResponse` | Join private lobby | Persistence integration |
| DELETE | `/api/v1/rooms/{roomId}` | JWT | Path room ID | 200/no body | Leave lobby or reject active leave | Lobby integration |
| POST | `/api/v1/rooms/{roomId}/ready` | JWT | `{ ready: boolean }` | 200/no body | Set lobby readiness | Persistence integration |
| POST | `/api/v1/matches` | JWT | `{ roomId }` | `MatchResponse` | Start match | Persistence/authorization integration |
| POST | `/api/v1/matches/{matchId}/commands` | JWT | `commandId`, `commandType`, `stateVersion`, `payload` | `MatchResponse` | REST match command | Persistence integration; not WebSocket-wide |
| POST | `/api/v1/realtime/tickets` | JWT | `{ roomId }` | `ticket`, `expiresAt` | Issue 30-second socket ticket | Persistence/WebSocket integration |
| GET | `/api/v1/history` | JWT | None | Match history array | Own history | Service/persistence integration |
| GET | `/api/v1/statistics` | JWT | None | Statistics | Own statistics | Service/persistence integration |
| POST | `/api/v1/players/{accountId}/block` | JWT | Path account ID | 200/no body | Block player | Persistence integration |
| DELETE | `/api/v1/players/{accountId}/block` | JWT | Path account ID | 200/no body | Unblock player | Persistence integration |
| POST | `/api/v1/moderation/reports` | JWT | `targetAccountId`, category, details | Report ID string | Create report | Persistence integration |
| GET | `/api/v1/moderation/admin/reports` | JWT + ADMIN | None | Report array | Open reports | Security integration |
| PATCH | `/api/v1/moderation/admin/reports/{reportId}` | JWT + ADMIN | `{ status }` | 200/no body | Review report | Persistence/security integration |
| GET | `/actuator/health` | No | None | Health JSON | Health check | Context/startup coverage |

## REST integration findings

### Verified

- Guest, refresh, revoke, profile, room, match, ticket, history, moderation and deletion endpoints derive identity from the JWT subject. No client-submitted account ID is accepted for identity.
- `POST /api/v1/rooms/join` requires the persisted invitation token. Room membership and account state are checked.
- Match start and command processing derive participants and room membership from persisted state.
- Validation failures use a stable `ApiError` JSON object containing `timestamp`, `status`, `error`, and `message`.
- Protected endpoints reject missing and invalid bearer tokens. Revoked sessions are checked by the JWT decoder.
- CORS rejects wildcard origins and requires explicit configured origins.
- The guest refresh retry protocol uses a persisted request ID and encrypted retry response.
- Account deletion closes active sockets and follows lobby/match departure rules.

### Fixed in this audit

- Provider Google/Apple request DTOs now invoke Bean Validation with `@Valid`.
- Room ready-state JSON now rejects missing/null `ready` instead of silently deserializing as false.
- A validation unit test covers both boundaries.

### Findings

1. **Age policy is not implemented.** Guest requests do not carry date of birth or a server age result. The 18+/legal-review requirements remain a launch blocker.
2. **REST match-command representation differs from WebSocket.** REST `payload` is a string, while WebSocket uses `payload.tokenId`. The REST endpoint is usable, but independent mobile code must not assume the WebSocket object shape.
3. **No pagination.** History and moderation list endpoints are intentionally bounded lists rather than paginated. This is undocumented but no existing mobile contract requires pagination.
4. **Provider validation remains partial HTTP coverage.** Provider signature/issuer/audience/expiry validation and account lifecycle routes have focused tests, but a full unauthenticated HTTP matrix for malformed provider payloads remains incomplete.
5. **Account deletion legal retention/deletion exceptions are unresolved** and guest deletion-code TTL is explicitly fail-closed.

### Guest upgrade and account-switch behavior

The guest upgrade routes use the same Google/Apple token verifier as provider
sign-in. An unlinked identity is attached to the authenticated guest; account,
profile, statistics, history, room membership and current session IDs remain
unchanged. A conflicting provider identity returns a safe 409 and no target
account ID. Confirmation requires a new provider proof, the original active
guest session, and explicit `confirmed:true`.

The one-use confirmation value is 256-bit random, stored as a hash, bound to
the guest account/session, and expires after five minutes by default. Switch
completion and guest deletion are one MySQL transaction; old guest sessions
are removed and realtime connections are closed after commit. Cancellation,
expiry, wrong proof and rollback preserve the guest. Progress is not merged:
confirmed switch follows the existing guest deletion policy and anonymizes
retained history. Switching is blocked while assigned to an open room or active
match, including disconnected players and completed/abandoned matches whose
room membership has not ended. Linking an identity without changing account
ownership is permitted during gameplay.

## Authentication integration

### Session response

`SessionResponse` contains:

- `accountId`
- `profileId`
- `displayName`
- `sessionId`
- `accessToken`
- `refreshToken`
- `expiresInSeconds`
- `warning`

The access token is HS256 JWT with issuer, audience, subject account ID, `session_id`, issue time and expiration. It expires after 900 seconds for guest/provider session issuance. The client must persist the refresh token and session/request state securely; ordinary app storage is insufficient for bearer credentials.

Recommended secure storage:

- Secure/mobile keychain or equivalent encrypted storage: refresh token.
- Secure/mobile keychain or equivalent encrypted storage: session ID and `requestId` state needed for a legitimate refresh retry.
- Access token may be held in memory and optionally persisted in secure storage only if needed for app restart continuity.
- The device binding belongs to the guest device identity and must be persisted securely; it is not secret bearer credential material, but it must not be sent in URLs or logs.

Never store JWT, refresh tokens or Apple/Google identity tokens in ordinary plain preferences or source code.

### Refresh behavior

The approved request-ID retry behavior is implemented. A retry using the same old refresh token and request ID returns the encrypted original result until the replacement token is first used. Other old-token reuse revokes the session. The mobile client must persist request ID before sending a refresh request and keep it stable across network retries.

The mobile client must:

1. Send only one refresh request at a time.
2. Persist `requestId` before sending.
3. Retry only with the same old token and request ID.
4. Re-authenticate if reuse/revocation or invalid-token errors occur.
5. Replace the refresh token and session response only after successful rotation.

## WebSocket findings

### Verified implementation

- Endpoint: `/ws/v1`
- Ticket endpoint: `POST /api/v1/realtime/tickets`
- Ticket lifetime: 30 seconds
- Ticket storage: SHA-256 hash only
- First frame: `{"type":"authenticate","ticket":"...","appVersion":"1.2.3"}`
- Plain JSON text frames; binary frames are rejected.
- Maximum text/binary frame: 16 KiB.
- Ping: 25 seconds.
- Pong timeout: 60 seconds.
- Command rate limit: 10 commands/account/one-second window.
- One authoritative socket per account; a newer socket replaces the previous command connection.
- The ticket is consumed once and rechecked against active session and room membership.
- Room and active-match snapshots are sent after authentication.
- Duplicate match and rematch commands are persisted and handled idempotently.
- Room membership and session activity are checked on commands and heartbeat.

### Envelope

Client command:

```json
{
  "type": "command",
  "commandId": "UUID",
  "stateVersion": 12,
  "roomId": "ROOM_ID",
  "matchId": "MATCH_ID",
  "command": "ROLL",
  "payload": {
    "tokenId": "TOKEN_ID"
  }
}
```

Server event:

```json
{
  "type": "event",
  "eventId": "UUID",
  "stateVersion": 12,
  "roomId": "ROOM_ID",
  "matchId": "MATCH_ID",
  "event": "EVENT_NAME",
  "snapshot": {},
  "code": "OPTIONAL_ERROR_CODE"
}
```

Supported commands: `JOIN_ROOM`, `ROLL`, `MOVE`, `I_AM_BACK`, `LEAVE_MATCH`, `REMATCH_REQUEST`, `REMATCH_ACCEPT`, `REMATCH_DECLINE`.

Examples of server events include `ROOM_SNAPSHOT`, `PLAYER_CONNECTED`, `PLAYER_DISCONNECTED`, `MATCH_SNAPSHOT`, `DICE_ROLLED`, `TOKEN_MOVED`, `TOKEN_CAPTURED`, `TURN_CHANGED`, `MATCH_COMPLETED`, `PLAYER_RECLAIMED`, `PLAYER_LEFT`, `MATCH_ABANDONED`, rematch lifecycle events and `COMMAND_REJECTED`.

### WebSocket mismatches and issues

1. The implementation does not return a JSON authentication-success frame by itself; it sends `ROOM_SNAPSHOT` and optionally an active-match `MATCH_SNAPSHOT`.
2. Invalid authentication is closed with policy/close status rather than a JSON authentication rejection.
3. `appVersion` format is not globally validated at socket authentication; only rematch request/accept checks enforce it. This matches the approved rematch compatibility behavior.
4. Server event names beyond the explicitly approved rematch and snapshot names are implementation-defined but the implementation emits stable names. An independent client should treat unknown event names as ignorable and rely on authoritative snapshots.
5. The REST match-command payload is a string and should not be translated to the WebSocket `payload.tokenId` object shape.
6. No JSON authentication frame expiry detail is exposed beyond close code `1008`.
7. Broad concurrent socket broadcast/load behavior remains identified as incomplete test coverage.

## Gameplay authority

Server-authoritative behavior is present:

- Dice are generated by `SecureRandom` in the Java match service.
- The match row and match participant are locked/validated.
- The command must belong to the current player and an active human-controlled seat.
- ROLL and MOVE are validated through `LudoEngine`.
- Illegal moves, stale versions, duplicate command IDs and bot-controlled seats are rejected.
- Captures, safe squares, exact finishing, turn progression and winning state use the shared Java engine.
- Timer expiry, bot takeover, reclaim, deliberate leave and abandonment are persisted.
- Match state and event persistence occur transactionally.

No client board state is accepted. The REST and WebSocket command payloads only carry command identity, state version and token ID for MOVE.

## Testing status

The full Java 25 Maven verification now passes with **103 tests, 0 failures,
0 errors, 0 skipped**. The focused audit run passed **20 selected security,
guest, ticket, WebSocket and match tests**.

Existing MySQL 8.4 Testcontainers coverage includes:

- Migration and Hibernate mapping validation.
- Guest and registered identity persistence.
- Guest repeat/concurrency/restart/rollback.
- Guest Google/Apple upgrade preserving IDs, room membership and history.
- Provider conflict challenge, fresh-proof switch, cancellation, expiry, replay,
  concurrent completion, active-room restrictions and transaction rollback.
- Provider token signature, issuer, audience and expiry validation using local
  signed test keys.
- Refresh retry concurrency.
- Account deletion and revocation paths.
- Ticket issue/consume/replay/binding.
- Room/lobby expiration and creator transfer.
- Match start and concurrent commands.
- Disconnect, reclaim and abandonment.
- Rematch request, acceptance, decline, expiry, restart recovery and concurrency.
- WebSocket ticket/session and rematch event coverage.
- JWT, CORS and security integration.

Test gaps that matter to independent mobile integration:

- Full HTTP matrix for Google/Apple malformed payloads and provider failures.
- HTTP profile update/read coverage.
- Valid/invalid refresh HTTP lifecycle beyond service-level concurrency.
- HTTP room ready null validation.
- REST match command HTTP valid/invalid/duplicate cases.
- A two-player conflicting WebSocket command test in addition to service/concurrency coverage.
- Explicit mobile reconnect test after access-token expiry and refresh.

## Production readiness

Blocking before mobile integration:

- Age-verification decision and implementation.
- Production HTTPS/WSS.
- Production dedicated database user and Flyway migration user.
- Production database CA trust and `VERIFY_IDENTITY`.
- REMATCH minimum client version must remain unset or become owner-approved.
- Apple/Google provider credentials and Apple revocation credentials.
- Guest deletion code TTL.
- Published support contact and legal privacy/deletion policy.

Non-blocking implementation details:

- Improve REST match payload documentation.
- Add HTTP provider/profile/refresh integration matrices.
- Clarify stable event-name documentation and unknown-event handling.
- Complete broad WebSocket broadcast/load tests.

## Security findings

No confirmed hardcoded credential or private key file was found by repository filename checks. JWT and session encryption keys remain environment-only. WebSocket and REST identity derive account/session data from the authenticated JWT or consumed ticket, not client account IDs.

Potential exposure:

- `IllegalStateException` and `IllegalArgumentException` are translated consistently for account-level failures, but some provider and infrastructure exceptions use Spring `ResponseStatusException`/default handling.
- Internal exception details are not included in custom `ApiError` handlers.
- CORS rejects wildcard origins.
- WebSocket Origin enforcement uses the same explicit CORS origin list.

