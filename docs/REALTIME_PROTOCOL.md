# Realtime Protocol

This document records the approved plain JSON WebSocket V1 contract. The
owner approved `REALTIME_PROTOCOL_PROPOSAL_V1.md` and selected the snapshot
schema and operational limits below. This document is the client-facing source
of truth.

## Approved transport

- Use plain JSON WebSocket over WSS; STOMP is not selected.
- REST handles authentication, profiles, room create/join/leave, ready state,
  match start, history, statistics, reports, blocks, account deletion and
  version compatibility.
- Realtime messages carry room updates, presence, authoritative match
  snapshots, dice/move/capture results, timer updates, bot actions, reconnect
  updates and completion/abandonment results.
- Rematch offers and responses use the commands and events specified below.
- Clients receive authoritative snapshots, not independently committed game
  state.

## Connection security

- Obtain a single-use connection ticket, expiring after 30 seconds and bound
  to the issuing account and session.
- A ticket cannot be replayed or used by another account/session.
- On a new authenticated socket for one account, the previous socket loses
  command authority. Its session and seat remain unchanged.
- Check room membership and current seat eligibility for every command.
- All external realtime traffic uses WSS.
- The authenticated REST ticket response contains `ticket` and `expiresAt`.
  The first socket text frame is
  `{"type":"authenticate","ticket":"...","appVersion":"1.2.3"}`.
  `appVersion` is optional so existing authentication and guest sessions
  continue to work. A client that omits it or reports an invalid version may
  connect and continue compatible existing gameplay, but cannot request or
  accept a rematch.
- After successful authentication, the server sends `ROOM_SNAPSHOT` and an
  active-match `MATCH_SNAPSHOT` when one exists.

## Command processing

Commands include a unique command ID and state version. Process duplicate
identity/idempotency before stale-version checks. A duplicate returns the
current authoritative state without reapplying the command. Ordinary stale
commands are rejected; approved “I'm back” and deliberate-leave commands are
checked against current eligibility rather than rejected solely for an old
version. Match state and corresponding events commit atomically; broadcast
only after commit.

## Approved V1 wire details

- WebSocket URL: `/ws/v1`; ticket endpoint: `POST /api/v1/realtime/tickets`.
- Ticket request: `{ "roomId": "<room-id>" }`; response:
  `{ "ticket": "<opaque-single-use-value>", "expiresAt": "<ISO-8601>" }`.
- Match `snapshot` is the serialized `GameState` record:
  `players`, `tokens`, `currentPlayer`, `phase`, `diceValue`, `legalMoves`,
  `consecutiveSixes`, `turnNumber`, `winner`, and `message`.
- Room snapshots contain `roomId`, `status`, `creatorAccountId`, and active
  `players` with `accountId`, `seatNumber`, `ready`, `connected`, and
  `displayName`, plus nullable `rematchOffer`. When active,
  `rematchOffer` contains `offerId`, `matchId`, `requesterAccountId`,
  ISO-8601 `expiresAt`, and `acceptedAccountIds`. It is JSON `null` when
  there is no active offer.
- After a lobby creator-disconnect ownership transfer, connected room members
  receive the updated room state using the existing `ROOM_SNAPSHOT` event.
- Commands: `JOIN_ROOM`, `ROLL`, `MOVE`, `I_AM_BACK`, `LEAVE_MATCH`,
  `REMATCH_REQUEST`, `REMATCH_ACCEPT`, and `REMATCH_DECLINE`.
  `MOVE` carries `payload.tokenId`; `REMATCH_REQUEST` carries the completed
  `matchId`; accept and decline carry `payload.offerId`. Rematch request and
  accept commands require the app version reported during authentication to
  meet the configured minimum. Command IDs are UUIDs.
- Rematch events: `REMATCH_OFFERED`, `REMATCH_ACCEPTED`,
  `REMATCH_DECLINED`, and `REMATCH_LAPSED`. Their `snapshot` is a room
  snapshot, and their `stateVersion` is the completed match's current version.
  After unanimous acceptance, the server broadcasts `REMATCH_ACCEPTED`,
  followed by a fresh `MATCH_SNAPSHOT` with the new match ID and initial
  game state.
- Error events use `COMMAND_REJECTED` with a stable `code`, current version
  and current snapshot when a match is active.
- Limits: 25-second ping interval, 60-second pong timeout, 16 KiB text
  messages, maximum 10 commands per account per second. Close codes are
  `1008` for policy/auth violations, `1009` for oversized frames and `1011`
  for server failures.
- `I_AM_BACK` can reclaim a human seat unless deliberately left or the match
  has ended. `LEAVE_MATCH` immediately hands the seat to a bot permanently.
  If all humans deliberately leave, the match is immediately abandoned.
  Otherwise abandonment pauses the match after no connected controlling
  human and no human inside the 60-second disconnect grace remain, then
  abandons after a further 60 seconds unless a player reclaims.

## Rematch lifecycle and client compatibility

- Only the latest completed match in an `IN_MATCH` room can receive a request.
- Requests are accepted for five minutes after completion. An offer created
  during that period receives its full 60 seconds even if the request window
  closes first. If no offer is active at the end of the request window, the
  room closes.
- The requester is automatically accepted. Every original human participant
  must accept; one active offer is allowed per room.
- A connected original participant may decline; declining closes the room.
  If the 60-second deadline expires, the offer lapses and the room closes.
- Every original participant must still be in the room and connected for a
  rematch request. A disconnected participant cannot accept an offer, and a
  rematch cannot be created unless all original participants remain present
  and connected. The new match preserves the prior participants, seats,
  colours, and display-name snapshots, while starting with fresh game state
  and human control.
- The first `authenticate` frame may include `appVersion` in numeric
  `major.minor.patch` form. `REMATCH_MINIMUM_CLIENT_VERSION` configures the
  minimum. If the setting is unset/invalid, or the reported version is
  missing/invalid/below minimum, rematch request and acceptance are rejected
  with `COMMAND_REJECTED` (`REMATCH_DISABLED` or
  `CLIENT_VERSION_UNSUPPORTED`). Decline is not version-gated.
- At application recovery, each active offer receives a fresh 60-second
  acceptance deadline. The five-minute post-match request deadline remains
  wall-clock based and is not extended by an outage.

Ticket issuance/consumption, room authorization, socket replacement,
snapshots, commands, presence and match lifecycle broadcasts are implemented.
MySQL integration coverage verifies authenticated ticket issuance, room-bound
command rejection, ticket replay rejection, timeout/reclaim and abandonment.
Multi-player live broadcast races and load behavior are not yet covered.

