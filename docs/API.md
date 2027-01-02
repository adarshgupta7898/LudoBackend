# Backend API Reference

This reference documents the implemented rematch WebSocket contract. Other
REST and realtime V1 behavior is described in
[REALTIME_PROTOCOL.md](./REALTIME_PROTOCOL.md).

## Guest upgrade and account switching

Provider sign-in (`POST /api/v1/auth/google` and `/apple`) remains a separate,
unauthenticated sign-in flow. It does not upgrade the currently authenticated
guest. Upgrade routes require that guest's bearer token and derive account and
session IDs from its JWT.

### Link an unlinked provider identity

`POST /api/v1/auth/upgrade/google` accepts the verified Google identity token.
`POST /api/v1/auth/upgrade/apple` accepts an Apple identity token, `platform:
"ios"`, an authorization code and an optional nonce. Apple verification
exchanges the authorization code and checks the signed subjects. The same
account and profile IDs are retained, and the account becomes `REGISTERED`;
the current session and refresh token remain valid. Success is `200`:

```json
{
  "status": "LINKED",
  "accountId": "<current-account-id>",
  "profileId": "<current-profile-id>",
  "displayName": "Player",
  "provider": "GOOGLE"
}
```

### Provider identity already owned by another account

An upgrade does not merge or switch accounts. If the provider identity is
already linked elsewhere and the guest is not assigned to a room or match, the
upgrade returns `409` with an opaque, one-use confirmation token and no target
account identifier:

```json
{
  "code": "PROVIDER_ACCOUNT_CONFLICT",
  "confirmationToken": "<one-time-token>",
  "expiresAt": "<ISO-8601 timestamp, five minutes after issuance>",
  "warning": "That provider identity is linked to another account. Confirming switches accounts; guest progress will not carry over."
}
```

The token contains 256 bits of randomness; only its SHA-256 hash is stored.
The request is bound to the authenticated guest account and session. The
server stores only a hash of the provider subject for comparison. A second
pending switch for the same guest returns `409 SWITCH_ALREADY_PENDING`.

The user must explicitly confirm and prove control of the same provider
identity again. Obtain fresh provider credentials after showing the warning.
Google:

```http
POST /api/v1/auth/account-switch/confirm/google
Authorization: Bearer <guest-access-token>
Content-Type: application/json

{
  "confirmationToken": "<one-time-token>",
  "identityToken": "<fresh Google identity token>",
  "confirmed": true
}
```

Apple additionally requires `platform`, `appleAuthorizationCode`, and an
optional `nonce`:

```json
{
  "confirmationToken": "<one-time-token>",
  "identityToken": "<fresh Apple identity token>",
  "platform": "ios",
  "appleAuthorizationCode": "<fresh authorization code>",
  "nonce": "<optional nonce>",
  "confirmed": true
}
```

Successful confirmation returns the existing provider sign-in
`SessionResponse` for the target account. The server transaction creates its
session, consumes the confirmation, and deletes the old guest using the
approved account-deletion policy. The guest profile and statistics are
removed; retained history is anonymized, not transferred. Guest sessions are
revoked and the old socket is closed after commit. A transaction failure
preserves the guest and leaves the confirmation usable.

Switching is blocked with `409 ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME` while the
guest is a member of an open room or participant in an active match. This
includes disconnected seats. A finished/abandoned game still blocks switching
while its room membership remains open; leave the room or wait for it to close.
Linking an identity to the same guest does not change account ownership and
does not alter room or match state.

Cancel all pending switches for the authenticated guest with:

```http
POST /api/v1/auth/account-switch/cancel
Authorization: Bearer <guest-access-token>
```

It returns `204`; cancellation or expiry retains the guest and its sessions.
The confirmation expires after five minutes (`ACCOUNT_SWITCH_CONFIRMATION_TTL_SECONDS`,
allowed range 1–600 seconds). Expired confirmation returns `410
SWITCH_CONFIRMATION_EXPIRED`; replay, cancellation, wrong session, or invalid
proof cannot complete the switch. Lifecycle errors use
`{ "timestamp", "status", "code", "message" }`.

Never log or store raw provider identity tokens, Apple authorization codes,
confirmation tokens, access tokens, or refresh tokens.

## WebSocket authentication and app version

Obtain a single-use ticket with `POST /api/v1/realtime/tickets`, then connect
to `/ws/v1`. The first text frame authenticates the socket:

```json
{
  "type": "authenticate",
  "ticket": "<single-use-ticket>",
  "appVersion": "1.2.3"
}
```

`appVersion` is optional to preserve existing authentication and guest-session
behavior. Report it on every new socket connection. Its accepted syntax is
three non-negative numeric components (`major.minor.patch`); leading zeroes
are not accepted except for the value `0`.

The server reads the configurable `REMATCH_MINIMUM_CLIENT_VERSION` setting.
Until it is set to a valid version, rematch requests and acceptances fail
closed. Missing, malformed, or lower-than-minimum client versions also fail
closed. These rejections use the existing `COMMAND_REJECTED` event contract.
Decline is not version-gated.

## Commands

All commands use the existing envelope with a UUID `commandId`, the current
`stateVersion`, and the authenticated socket's `roomId`.

### Request a rematch

```json
{
  "type": "command",
  "commandId": "b81fd0a1-07c5-40b5-a672-7f6efffb2d81",
  "stateVersion": 12,
  "roomId": "<room-id>",
  "command": "REMATCH_REQUEST",
  "matchId": "<completed-match-id>"
}
```

Only an original human participant still in the room may request a rematch
for the latest completed match, during the five-minute request window. Every
original player must still be in the room and connected. The requester is
automatically accepted. A repeated command ID is idempotent.

### Accept an offer

```json
{
  "type": "command",
  "commandId": "8bd4023c-6e25-4978-b7bf-638810885fd5",
  "stateVersion": 13,
  "roomId": "<room-id>",
  "command": "REMATCH_ACCEPT",
  "payload": {
    "offerId": "<offer-id>"
  }
}
```

Every original human participant must accept within the offer's 60-second
deadline and remain in the room and connected. A disconnected participant
cannot accept; if all participants are not eligible, the rematch is unavailable.
Duplicate acceptance does not create another match.

### Decline an offer

```json
{
  "type": "command",
  "commandId": "de47d211-9bc5-4975-8e2a-b5102be55fee",
  "stateVersion": 13,
  "roomId": "<room-id>",
  "command": "REMATCH_DECLINE",
  "payload": {
    "offerId": "<offer-id>"
  }
}
```

An eligible original participant may decline; declining closes the room.
Decline remains available even when a client version is unsupported so a
connected player can terminate an offer.

## Events and snapshots

- `REMATCH_OFFERED`
- `REMATCH_ACCEPTED`
- `REMATCH_DECLINED`
- `REMATCH_LAPSED`
- `ROOM_SNAPSHOT`
- `MATCH_SNAPSHOT`

`ROOM_SNAPSHOT.snapshot.rematchOffer` is `null` when no offer is active.
Otherwise it contains exactly the offer identity, source match, requester,
expiry, and accepted account IDs:

```json
{
  "offerId": "<offer-id>",
  "matchId": "<completed-match-id>",
  "requesterAccountId": "<requester-account-id>",
  "expiresAt": "<ISO-8601 timestamp>",
  "acceptedAccountIds": ["<accepted-account-id>"]
}
```

Rematch lifecycle events carry a room snapshot. After unanimous acceptance,
the server broadcasts `REMATCH_ACCEPTED`, followed by `MATCH_SNAPSHOT` for a
new match ID with fresh game state and the original participants, seats,
colours, and display-name snapshots. The previous match and its history are
preserved.

Errors use `COMMAND_REJECTED` with the existing envelope fields and a stable
code. Compatibility codes are `REMATCH_DISABLED` and
`CLIENT_VERSION_UNSUPPORTED`; lifecycle and eligibility failures include
`REMATCH_UNAVAILABLE`, `REMATCH_WINDOW_CLOSED`, `PLAYER_NOT_ELIGIBLE`, and
`PLAYER_DISCONNECTED`.

## Account deletion REST paths

- `DELETE /api/v1/account-deletion` deletes the authenticated account.
- `POST /api/v1/account-deletion/verification-code` registers a one-time,
  app-generated random guest deletion code; only the hash is stored.
- `GET /api/v1/web/account-deletion` serves the public web form.
- `POST /api/v1/web/account-deletion` accepts the code and always returns a
  generic confirmation page.

Guest code registration requires `ACCOUNT_DELETION_CODE_TTL_SECONDS` to be
configured. The value is a positive number of seconds; while
unset, registration fails with `503 SERVICE_UNAVAILABLE`. Deletion removes
sign-in/profile data, revokes sessions, preserves a non-PII account tombstone,
and anonymizes retained match history and events. Apple revocation is attempted
when the account has an Apple identity; an unavailable/failed attempt is
recorded without credentials and does not block deletion.

Apple sign-in requires an authorization code and configured Apple client ID,
team ID, key ID, and Base64-encoded PKCS#8 private key. The server verifies
both identity tokens and rejects a subject mismatch; a supplied nonce must
match the signed token claim.
