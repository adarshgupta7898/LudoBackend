# Backend API

## Implemented REST endpoints

These are implementation endpoints; the realtime V1 contract is approved in
[`REALTIME_PROTOCOL.md`](../../docs/REALTIME_PROTOCOL.md), while several REST
request/response details remain implementation-specific.
Request validation failures return `400`; authentication failures return
`401`; forbidden operations return `403`. Database and provider errors are
not converted into successful fallback responses.

### Authentication

- `POST /api/v1/auth/guest` accepts `deviceId` and optional `displayName`; creates or resumes a device-bound guest session. Concurrent requests with the same binding converge on the same account.
- `POST /api/v1/auth/refresh` accepts `refreshToken` and UUID `requestId`; encrypted same-request retry returns the original rotation response until the replacement token is used. Other old-token reuse revokes the session.
- `POST /api/v1/auth/sessions/revoke` accepts `sessionId`; only the owning account may revoke it.
- `POST /api/v1/auth/google` verifies Google signature, issuer, audience and time claims.
- `POST /api/v1/auth/apple` verifies Apple signature, issuer, audience, expiry and nonce when supplied; platform must be `ios`. It exchanges the required authorization code and stores the returned Apple refresh token encrypted for revocation.
- Email/password authentication is not implemented because it is excluded by the approved Release 1 decisions.

Apple sign-in is unavailable unless `APPLE_CLIENT_ID`, `APPLE_TEAM_ID`,
`APPLE_KEY_ID`, and `APPLE_PRIVATE_KEY_BASE64` are configured. The private key
value is Base64-encoded PKCS#8 PEM content and must be provided through a
secret manager/environment, never committed. The submitted identity token and
the identity token returned from the authorization-code exchange must resolve
to the same Apple subject.

### Guest provider upgrade

The authenticated guest account ID and session ID come from the JWT; request
bodies do not accept either value.

- `POST /api/v1/auth/upgrade/google` accepts `{ "identityToken": "..." }`.
- `POST /api/v1/auth/upgrade/apple` accepts
  `{ "identityToken": "...", "platform": "ios", "appleAuthorizationCode": "...", "nonce": "..." }`.
- Successful linking returns `200` with
  `{ "status": "LINKED", "accountId": "...", "profileId": "...", "displayName": "...", "provider": "GOOGLE|APPLE" }`.
  The account kind becomes `REGISTERED`; the existing account/profile IDs,
  progress and current session are retained.
- A provider already owned by another account returns `409
  PROVIDER_ACCOUNT_CONFLICT`, an opaque `confirmationToken`, `expiresAt`, and
  warning; no target account ID is returned. The guest is not changed.

### Confirmed account switch

- `POST /api/v1/auth/account-switch/confirm/google` accepts
  `confirmationToken`, a fresh `identityToken`, and `confirmed: true`.
- `POST /api/v1/auth/account-switch/confirm/apple` accepts those fields plus
  `platform: "ios"`, a fresh `appleAuthorizationCode`, and optional `nonce`.
- Both require the original active guest session and return the target
  account's normal `SessionResponse` on success.
- `POST /api/v1/auth/account-switch/cancel` requires the active guest session,
  accepts no body, and returns `204`.

The confirmation token is generated from 32 random bytes, stored only as a
SHA-256 hash, bound to the initiating guest session, and expires after five
minutes. Set `ACCOUNT_SWITCH_CONFIRMATION_TTL_SECONDS` to 1–600 seconds; the
default is 300. Only one live pending switch is allowed per guest. Cancellation,
expiry, wrong provider proof, or a failed transaction leaves the guest intact.
Confirmed switching atomically creates the target session and applies guest
deletion; old guest sessions are deleted and the old socket is closed after
commit. Guest history is anonymized under the existing deletion policy and is
not transferred.

Switching returns `409 ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME` while the guest is
in an open room or active match, including disconnected seats. A finished or
abandoned game continues to block switching while the guest remains assigned
to an open room. Provider linking to the same guest does not switch accounts
and may occur without changing room/match membership.

Lifecycle error bodies contain `timestamp`, `status`, `code`, and `message`.
Stable switch codes include `GUEST_ACCOUNT_REQUIRED`,
`PROVIDER_ACCOUNT_CONFLICT`, `SWITCH_ALREADY_PENDING`,
`ACCOUNT_SWITCH_BLOCKED_ACTIVE_GAME`, `SWITCH_CONFIRMATION_REQUIRED`,
`SWITCH_IDENTITY_MISMATCH`, `SWITCH_TOKEN_INVALID`,
`SWITCH_CONFIRMATION_EXPIRED`, `GUEST_SESSION_INVALID`,
`PROVIDER_ACCOUNT_UNAVAILABLE`, and `ACCOUNT_SWITCH_FAILED`.
Provider signature, issuer, audience, expiry, Apple code, and applicable nonce
checks use the same verifier as provider sign-in. Raw provider credentials and
confirmation tokens are never persisted or logged.

## Profiles

- `GET /api/v1/profile`
- `PUT /api/v1/profile`

## Account deletion

- `DELETE /api/v1/account-deletion` (authenticated) deletes the caller's account.
- `POST /api/v1/account-deletion/verification-code` (authenticated guest only)
  accepts a one-time random code generated by the mobile app. The backend
  stores only its SHA-256 hash and configured expiry.
- `GET /api/v1/web/account-deletion` serves the public deletion form.
- `POST /api/v1/web/account-deletion` accepts the one-time code and returns a
  generic result so an invalid code does not disclose account existence.

Set `ACCOUNT_DELETION_CODE_TTL_SECONDS` to a positive value.
Until it is configured, guest verification-code registration returns
`503 SERVICE_UNAVAILABLE`; no expiry duration is assumed by the application.
Code submission is single-use and concurrent submissions can delete the
account at most once.

Deletion revokes sessions and realtime tickets, removes profile/provider
sign-in data and statistics, ends lobby membership or marks an active match
seat as a deliberate leave, anonymizes retained match history/events, and
attempts Apple token revocation without blocking deletion. A non-PII account
tombstone remains for relational integrity and operational match continuity.
Legal retention periods and deletion exceptions remain unresolved; the service
does not invent a retention schedule or purge retained data on a timer.

## Rooms

- `POST /api/v1/rooms`
- `POST /api/v1/rooms/join`
- `POST /api/v1/rooms/{roomId}/ready`
- `DELETE /api/v1/rooms/{roomId}`

In a lobby, a creator disconnected for 60 seconds is replaced by the
earliest-joined connected member. If none is eligible, the room closes and
its active lobby memberships are released. Ownership changes are reflected
in the existing `ROOM_SNAPSHOT`; no REST endpoint or WebSocket event type is
added.

## Matches

- `POST /api/v1/matches`
- `POST /api/v1/matches/{matchId}/commands`

Match creation takes a room ID; participants are derived from persisted room
membership and readiness, not from caller-supplied account IDs. Commands use a
unique `commandId` and current `stateVersion`. Duplicate commands do not reapply
actions; stale commands are rejected. Match state and corresponding events are
persisted transactionally.

## Realtime

- `POST /api/v1/realtime/tickets` (authenticated JWT) accepts `roomId` and
  returns `{ "ticket": "...", "expiresAt": "..." }`. Tickets are opaque,
  single-use, room/account/session-bound, and expire after 30 seconds.
- Connect to `ws(s)://<host>/ws/v1`. The first text frame must be
  `{"type":"authenticate","ticket":"..."}`. A successful connection is
  implicitly subscribed only to the ticket's room.
- Client commands use the approved envelope with `type`, UUID `commandId`,
  `stateVersion`, bound `roomId`, `matchId` where applicable, `command`, and
  optional `payload`. Commands: `JOIN_ROOM`, `ROLL`, `MOVE`, `I_AM_BACK`,
  `LEAVE_MATCH`. `MOVE` payload contains `tokenId`; clients never submit dice.
- Server frames use `type:"event"`, `eventId`, `stateVersion`, room/match IDs,
  `event`, and `snapshot`. Match snapshots serialize the `GameState` record
  fields directly. Room snapshots contain room status, creator ID, and active
  players with account ID, seat, ready/connected flags, and display name.
- Events include room/presence snapshots, match snapshots, dice/move/capture/
  turn changes, bot takeover, reclaim, completion, abandonment and rejection.
  `COMMAND_REJECTED` includes a stable `code` and current snapshot/version.
- Operational policy: 25-second ping interval, 60-second pong timeout,
  16 KiB text-frame limit, and 10 commands/account/second. Close codes:
  `1008` policy/auth, `1009` oversized frame, `1011` server failure.
- Accepted state-changing commands are persisted before broadcast. Duplicate
  commands return a current snapshot without reapplying; stale versions are
  rejected. Ticket room binding is checked for every command.

## History and player safety

- `GET /api/v1/history`
- `GET /api/v1/statistics`
- `POST /api/v1/players/{accountId}/block`
- `DELETE /api/v1/players/{accountId}/block`
- `POST /api/v1/moderation/reports`
- `GET /api/v1/moderation/admin/reports` (requires `ROLE_ADMIN`)
- `PATCH /api/v1/moderation/admin/reports/{reportId}` (requires `ROLE_ADMIN`)

History/statistics are backed by persisted match results. Reports and moderation
actions are stored in MySQL; admin identity provisioning is not implemented.

## Not yet implemented or verified

Rematch, guest provider upgrade, confirmed account switching, and account
deletion are implemented. Apple sign-in/revocation is implemented but requires
owner-provided Apple credentials. Automated
retention/cleanup, production TLS termination, legal retention policy, and
the published support contact remain launch blockers. Admin role provisioning
is owner-operated and documented in `docs/ADMIN_PROVISIONING.md`. Local
`ludo_db` login and broad multi-player broadcast/load coverage remain unverified.
See [`REALTIME_PROTOCOL.md`](../../docs/REALTIME_PROTOCOL.md) for the approved
wire contract.
