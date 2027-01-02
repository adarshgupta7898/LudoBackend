# Mobile Backend Integration Guide

This guide documents behavior verified in the backend source and approved protocol documents. It does not define new or undocumented wire fields.

## Base URL and transport

Configure separate development and production base URLs. Use HTTPS for REST and WSS for WebSocket in production. Do not connect directly to MySQL.

Development WebSocket:

```text
ws://HOST:PORT/ws/v1
```

Production WebSocket:

```text
wss://HOST/ws/v1
```

## Secure storage

Persist these values securely:

- Guest `deviceId` or stable device binding.
- Refresh token.
- Session ID.
- Refresh request IDs before sending a refresh request.
- Access token if app restart continuity requires retaining it.

Do not persist credentials in ordinary preferences, analytics, logs or source code.

## Guest authentication

Create or resume a guest:

```http
POST /api/v1/auth/guest
Content-Type: application/json

{
  "deviceId": "<stable-device-binding>",
  "displayName": "Player 123"
}
```

Response status: `201`.

```json
{
  "accountId": "UUID",
  "profileId": "UUID",
  "displayName": "Player 123",
  "sessionId": "UUID",
  "accessToken": "<JWT>",
  "refreshToken": "<opaque token>",
  "expiresInSeconds": 900,
  "warning": "<guest recovery warning>"
}
```

Repeat the same valid `deviceId` to resume the guest account. Use the returned session and account IDs.

## Authorization

Send the access token:

```http
Authorization: Bearer <accessToken>
```

The JWT is short-lived. The server also checks that `sessionId` remains active.

## Refresh

```http
POST /api/v1/auth/refresh
Content-Type: application/json

{
  "refreshToken": "<old refresh token>",
  "requestId": "UUID"
}
```

Persist the request ID before sending the request. The same old token plus the same request ID may safely retry until the replacement token is used. Other reuse revokes the session.

On authentication failure, discard the protected session and require guest/provider sign-in again.

## Logout

```http
POST /api/v1/auth/sessions/revoke
Authorization: Bearer <accessToken>
Content-Type: application/json

{
  "sessionId": "<sessionId>"
}
```

Status: `204`.

## Provider sign-in

Google:

```http
POST /api/v1/auth/google
Content-Type: application/json

{
  "identityToken": "<Google identity token>"
}
```

Apple:

```http
POST /api/v1/auth/apple
Content-Type: application/json

{
  "identityToken": "<submitted Apple identity token>",
  "platform": "ios",
  "appleAuthorizationCode": "<authorization code>",
  "nonce": "<optional nonce>"
}
```

Both endpoints return `SessionResponse`. Provider sign-in availability is fail-closed until provider credentials are configured.

## Guest upgrade and account switching

Provider sign-in is separate from guest upgrade. `POST /api/v1/auth/google`
and `/apple` create or resume the provider account; they do not upgrade the
currently authenticated guest.

### Upgrade the current guest

Keep the guest access/refresh tokens and call the authenticated upgrade route
after obtaining provider credentials:

```http
POST /api/v1/auth/upgrade/google
Authorization: Bearer <guest-access-token>
Content-Type: application/json

{
  "identityToken": "<Google identity token>"
}
```

Apple requires an identity token and fresh authorization code, and uses the
existing `platform: "ios"` and optional nonce fields:

```json
{
  "identityToken": "<Apple identity token>",
  "platform": "ios",
  "appleAuthorizationCode": "<authorization code>",
  "nonce": "<optional nonce>"
}
```

A `200` response contains `status: "LINKED"`, the same account/profile IDs,
the existing display name, and the linked provider. The backend preserves
game history/statistics and room/match ownership because the account ID does
not change and marks the account `REGISTERED`. Keep using the existing
session; do not replace its refresh token. Repeating the same provider link
with that session is safe.

### Resolve an identity conflict

If that provider identity is owned by a different account, the upgrade returns
`409 PROVIDER_ACCOUNT_CONFLICT`. This is not a switch. It includes an opaque
`confirmationToken`, an ISO-8601 `expiresAt`, and a warning that guest progress
will not carry over. It does not disclose the target account ID. The guest,
profile, and session remain intact.

Present the warning and obtain explicit confirmation before continuing. The
token is short-lived (five minutes), single-use, session-bound, and only its
SHA-256 hash is stored server-side. The final request must prove control of the
same provider again with fresh credentials:

```http
POST /api/v1/auth/account-switch/confirm/google
Authorization: Bearer <original-guest-access-token>
Content-Type: application/json

{
  "confirmationToken": "<confirmationToken>",
  "identityToken": "<fresh Google identity token>",
  "confirmed": true
}
```

For Apple use `/confirm/apple` and include
`"platform": "ios"`, a fresh `appleAuthorizationCode`, and an optional nonce.
The server validates the provider identity and subject again. A successful
response is the target account's usual `SessionResponse`; replace the guest
session with this returned target session. The old guest is then deleted
according to the existing deletion policy: its profile, statistics, provider
link, and sessions are removed, retained history is anonymized, and no guest
progress is transferred. Old guest WebSocket connections close after commit.
The transition is transactional; on failure the guest remains usable and the
challenge is not consumed.

Cancellation does not need the challenge token:

```http
POST /api/v1/auth/account-switch/cancel
Authorization: Bearer <guest-access-token>
```

It returns `204` and cancels pending switches for that guest account.
Cancellation and expiry preserve the guest account/session. If the initiating
response was lost, cancel first and then restart the upgrade. A challenge
expired after five minutes returns `410 SWITCH_CONFIRMATION_EXPIRED`. Invalid,
replayed, cancelled, or wrong-session tokens cannot switch accounts.

Switching is blocked with `409 ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME` while the
guest belongs to an open room or active match, including disconnected players.
A completed or abandoned match still blocks switching while its room remains
open with the guest assigned. Leave the room or wait for it to close. Linking
a provider to the same guest does not switch accounts and does not change game
state.

Lifecycle error responses have `timestamp`, `status`, `code`, and `message`.
Handle `SWITCH_ALREADY_PENDING` by calling cancel; handle provider-proof
failures by re-running the native provider authentication flow. Never put
provider tokens, Apple authorization codes, confirmation tokens, or backend
session tokens in ordinary storage, URLs, analytics, or logs.

## Profile

Read:

```http
GET /api/v1/profile
Authorization: Bearer <accessToken>
```

Update:

```http
PUT /api/v1/profile
Authorization: Bearer <accessToken>
Content-Type: application/json

{
  "displayName": "Player Name",
  "avatarCode": "avatar-01"
}
```

`displayName` length is 3–20 characters and may contain letters, numbers and spaces only.

## Rooms

Create:

```http
POST /api/v1/rooms
Authorization: Bearer <accessToken>
```

Join:

```http
POST /api/v1/rooms/join
Authorization: Bearer <accessToken>
Content-Type: application/json

{
  "code": "ABC123",
  "invitationToken": "<per-room invitation token>"
}
```

Ready:

```http
POST /api/v1/rooms/{roomId}/ready
Authorization: Bearer <accessToken>
Content-Type: application/json

{
  "ready": true
}
```

Leaving an active match is not a lobby REST leave operation. Use the WebSocket `LEAVE_MATCH` command.

## Match and history

Start a match:

```http
POST /api/v1/matches
Authorization: Bearer <accessToken>
Content-Type: application/json

{
  "roomId": "<roomId>"
}
```

The server creates participants and game state; do not submit player seats or board state.

REST command payload:

```json
{
  "commandId": "UUID",
  "commandType": "MOVE",
  "stateVersion": 12,
  "payload": "<tokenId>"
}
```

For gameplay in the approved realtime protocol, use WebSocket commands instead.

## WebSocket lifecycle

1. Obtain a ticket:

```http
POST /api/v1/realtime/tickets
Authorization: Bearer <accessToken>
Content-Type: application/json

{
  "roomId": "<roomId>"
}
```

2. Connect to `/ws/v1`.

3. Within 10 seconds, send the first text frame:

```json
{
  "type": "authenticate",
  "ticket": "<ticket>",
  "appVersion": "1.2.3"
}
```

`appVersion` is optional for existing gameplay but required for rematch request/acceptance once a minimum version is configured.

4. The server first sends `ROOM_SNAPSHOT`. An active match produces `MATCH_SNAPSHOT`.

5. Send commands using the current authoritative room/match state:

```json
{
  "type": "command",
  "commandId": "UUID",
  "stateVersion": 12,
  "roomId": "<roomId>",
  "matchId": "<matchId>",
  "command": "ROLL",
  "payload": {}
}
```

Move:

```json
{
  "type": "command",
  "commandId": "UUID",
  "stateVersion": 12,
  "roomId": "<roomId>",
  "matchId": "<matchId>",
  "command": "MOVE",
  "payload": {
    "tokenId": "<tokenId>"
  }
}
```

Supported lifecycle commands:

- `JOIN_ROOM`
- `ROLL`
- `MOVE`
- `I_AM_BACK`
- `LEAVE_MATCH`
- `REMATCH_REQUEST`
- `REMATCH_ACCEPT`
- `REMATCH_DECLINE`

## Reconnection

On application restart:

1. Refresh or reuse the access token/session.
2. Issue a fresh ticket for the active room.
3. Connect and authenticate with the ticket.
4. Replace local room/match state from `ROOM_SNAPSHOT` and `MATCH_SNAPSHOT`.
5. Send `JOIN_ROOM` if needed to request a current snapshot.

Do not reuse an already-consumed or expired ticket. A new authenticated socket replaces the previous socket for the account. The session and seat are not changed by socket replacement.

## Server events

The client should process authoritative event snapshots and ignore unknown event names rather than assume local state transitions.

Important events:

- `ROOM_SNAPSHOT`
- `MATCH_SNAPSHOT`
- `PLAYER_CONNECTED`
- `PLAYER_DISCONNECTED`
- `DICE_ROLLED`
- `TOKEN_MOVED`
- `TOKEN_CAPTURED`
- `TURN_CHANGED`
- `MATCH_COMPLETED`
- `MATCH_ABANDONED`
- `PLAYER_RECLAIMED`
- `PLAYER_LEFT`
- `REMATCH_OFFERED`
- `REMATCH_ACCEPTED`
- `REMATCH_DECLINED`
- `REMATCH_LAPSED`
- `COMMAND_REJECTED`

## Error handling

REST validation and application errors use this shape:

```json
{
  "timestamp": "ISO-8601",
  "status": 400,
  "error": "BAD_REQUEST",
  "message": "..."
}
```

Missing/invalid bearer credentials return security `401` behavior.

WebSocket command errors use:

```json
{
  "type": "event",
  "eventId": "UUID",
  "stateVersion": 12,
  "roomId": "<roomId>",
  "matchId": "<matchId-or-null>",
  "event": "COMMAND_REJECTED",
  "snapshot": {},
  "code": "ERROR_CODE"
}
```

Examples include `INVALID_COMMAND`, `INVALID_COMMAND_ID`, `ROOM_NOT_AUTHORIZED`, `RATE_LIMITED`, `MATCH_NOT_AUTHORIZED`, `STALE_OR_ILLEGAL_STATE`, `REMATCH_DISABLED`, `CLIENT_VERSION_UNSUPPORTED`, `REMATCH_UNAVAILABLE`, `PLAYER_DISCONNECTED`, and `INTERNAL_ERROR`.

## Required client behavior

- Never submit dice results or board state.
- Generate and persist a unique UUID command ID before sending.
- Keep the most recently received state version.
- Process duplicate commands by replacing state from the returned snapshot, not replaying a local transition.
- Refresh expired/revoked sessions instead of attempting to bypass authentication.
- Obtain a fresh ticket after every socket reconnect.
- Replace local state from server snapshots after reconnect.
- Treat unsupported or missing rematch client versions according to server `COMMAND_REJECTED` events.
- Do not store refresh tokens or JWTs in plain app preferences.

