# Realtime Protocol Proposal — V1

**Status: approved by owner on January 1, 2027; implementation is in progress.**

This approved contract preserves the plain JSON WebSocket transport and does
not add STOMP. `REALTIME_PROTOCOL.md` is the client-facing source of truth for
the additional approved snapshot and operational details.

## Proposed connection and ticket lifecycle

- Ticket request: `POST /api/v1/realtime/tickets`, authenticated with the
  existing JWT; request contains `roomId`.
- Response contains a cryptographically random opaque ticket and `expiresAt`.
- Ticket lifetime: 30 seconds; ticket is bound to the JWT subject, session ID
  and room; successful use atomically consumes it.
- Socket URL: `wss://<host>/ws/v1`.
- The first JSON frame authenticates with the ticket. No room data is sent
  before successful authentication.
- A new socket for an account revokes command authority from its previous
  socket without revoking that authentication session or changing seat state.

## Proposed JSON envelope

Client frame:

```json
{
  "type": "command",
  "commandId": "UUID",
  "stateVersion": 12,
  "roomId": "UUID",
  "matchId": "UUID",
  "command": "ROLL",
  "payload": {}
}
```

Server frame:

```json
{
  "type": "event",
  "eventId": "UUID",
  "stateVersion": 13,
  "roomId": "UUID",
  "matchId": "UUID",
  "event": "DICE_ROLLED",
  "snapshot": {}
}
```

The proposed request types are `JOIN_ROOM`, `ROLL`, `MOVE`, `I_AM_BACK` and
`LEAVE_MATCH`. Clients never submit dice values, resulting state, captures,
timers or outcomes.

## Proposed event names

`ROOM_SNAPSHOT`, `PLAYER_CONNECTED`, `PLAYER_DISCONNECTED`,
`MATCH_SNAPSHOT`, `DICE_ROLLED`, `TOKEN_MOVED`, `TOKEN_CAPTURED`,
`TURN_CHANGED`, `TIMER_UPDATED`, `BOT_TAKEOVER`, `PLAYER_RECLAIMED`,
`MATCH_COMPLETED`, `MATCH_ABANDONED`, `COMMAND_REJECTED`.

Each accepted state-changing event includes the complete authoritative
snapshot. A duplicate command returns the current snapshot and is not
reapplied. Ordinary stale commands are rejected; lifecycle commands follow
the approved current-eligibility rules.

## Proposed error and recovery behavior

- Authentication, room membership and seat eligibility are validated on
  every command.
- Invalid commands return `COMMAND_REJECTED` with a stable error code and
  current state version; they do not disclose other players' private data.
- After reconnect, the client sends `JOIN_ROOM` and receives a full current
  snapshot before issuing commands.
- Approved operational values: 25-second heartbeat, 60-second pong timeout,
  16 KiB text-frame limit, 10 commands/account/second, and close codes
  1008/1009/1011.

The owner approved serialized `GameState` fields as the match snapshot and
authorized lifecycle commands only as defined in `DECISIONS.md`.

