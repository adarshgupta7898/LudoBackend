# Ludo — Final Product Specification and Architecture Decision Record

**Status:** Approved  
**Release:** Release 1  
**Market:** India-first  
**Document type:** Final product and architecture decision record  
**Implementation status:** Release 1 guest upgrade and confirmed account switching authorized; see the backend API reference for implemented contracts.
**Legal status:** Retention, age verification and privacy review remain pending launch blockers.

---

# PART I — PRODUCT SPECIFICATION

## 1. Product scope

### 1.1 Release 1 features

Release 1 includes:

- Offline Ludo gameplay.
- Private online rooms for 2–4 human players.
- Room codes and shareable invitation links.
- Guest accounts.
- Google sign-in.
- Apple sign-in on iOS.
- Guest account upgrades.
- Server-authoritative online gameplay.
- Online timers.
- Disconnection handling and bot takeover.
- Explicit player reclaim.
- Rematches.
- Preset phrases and emojis only.
- Player profiles and built-in avatars.
- Match history.
- Basic statistics.
- Reporting and blocking.
- Report review and published support contact.
- Account deletion.
- Client version reporting and compatibility enforcement.
- India-first launch.
- Intended online age requirement of 18+, subject to legal review.

### 1.2 Excluded features

The following are not part of Release 1:

- Public matchmaking.
- LAN multiplayer.
- Free-text chat.
- Tournaments.
- Rankings and leaderboards.
- Monetization.
- Advertisements.
- Custom avatar uploads.
- Email/password authentication.
- Advanced statistics.

Firebase, PostgreSQL, Node.js backend and microservices are not selected technologies for this product.

---

## 2. Offline gameplay

Offline gameplay must remain unchanged.

It must continue to work without an account, internet connection or age verification.

### 2.1 Board and token rules

- 2–4 players.
- Four tokens per player.
- Shared track length: 52.
- Home lane length: 5.
- Final token step: 57.
- Yard position: -1.
- A six is required to enter a token.
- Starting track indices:
  - Red: 0
  - Blue: 13
  - Yellow: 26
  - Green: 39
- Safe squares: `0, 8, 13, 21, 26, 34, 39, 47`.
- One opposing token on an unsafe square can be captured.
- Two or more opposing tokens on a square are protected, including mixed-player stacks.
- Stacks do not block movement.
- An exact roll is required to finish.
- Overshooting the final position is illegal.
- A six, capture or finish grants an extra roll. Bonuses do not stack.
- A six with no legal move still grants another roll.
- The third consecutive six forfeits the turn; earlier moves remain.
- The first player to finish all four tokens wins.

### 2.2 Offline timers

- 30-second rolling timer only.
- Roll timeout passes the turn.
- No move-selection timer.
- A sole legal move is automatically applied by the offline UI.
- Multiple legal moves require player selection.
- Existing offline bot logic remains unchanged.
- Existing offline statistics remain intact.

---

## 3. Online rooms and lobby

### 3.1 Room rules

- Private rooms only.
- Minimum 2 and maximum 4 human players.
- Room code and shareable invitation link.
- No automatic bot filling of empty seats.
- Server assigns colours and seats.
- Players cannot choose online colours.

### 3.2 Seat arrangement

- Two players sit opposite each other, following the offline two-player arrangement.
- Three- and four-player games follow the offline clockwise order.
- Three-player games leave one position empty.

### 3.3 Match start

A match starts only when:

1. There are 2–4 human players.
2. All players are connected.
3. All players are Ready.
4. The room creator presses Start.

The server randomly selects the starting player for every new match.

### 3.4 Creator permissions

Before match start, the creator may:

- Remove players.
- Close the room.

### 3.5 Lobby expiry

- Inactivity expiry: 15 minutes.
- The inactivity timer resets when:
  - A player joins.
  - A player leaves.
  - A player changes Ready status.
  - Room settings change.
- Maximum lobby lifetime: 2 hours, even if active.
- If the creator disconnects for 60 seconds, ownership transfers to the earliest-joined player who is currently connected.
- If no eligible connected player exists for the transfer, close the room.

### 3.6 Expired rooms and room codes

When a room expires, display:

**"This room has expired"**

Room codes may be reused only after the previous room is closed.

Old invitation links must remain invalid. Reusing a room code must not make an old invitation link valid again.

---

## 4. Online game authority and rules

The server is authoritative for online gameplay.

The client must never determine:

- Dice results.
- Legal moves.
- Accepted moves.
- Token positions.
- Captures.
- Finishes.
- Turn transitions.
- Extra turns.
- Match results.
- Bot decisions.
- Timer expiry.
- Match abandonment.

Online gameplay must follow the existing offline rules unless an explicitly approved product decision changes them.

---

## 5. Online timers and automatic actions

### 5.1 Roll timer

- 30 seconds to roll.
- If the timer expires, the turn passes.

### 5.2 Move-selection timer

- 30 seconds to select a token when a choice is required.
- If it expires, the server selects and applies a legal move using deterministic Normal bot logic.
- If there is exactly one legal move, the server applies it automatically and records it as automatic.

### 5.3 Timer behaviour

- Timers continue while a player is disconnected, except when the match is paused under the abandonment countdown rule or during a server outage.
- Animation time is separate from decision time.
- Clients may animate an accepted action before the next decision timer begins.
- Bot actions are paced so players can follow the game.
- The client cannot control authoritative timers.

### 5.4 Abandonment pause

While the abandonment countdown is running:

- The match is paused.
- No bot moves occur.
- No turn timers run.
- A successful reclaim cancels the abandonment countdown.
- The match resumes with a fresh turn timer.

---

## 6. Missed turns and bot takeover

### 6.1 Missed-turn counting

A missed turn occurs when:

- The roll timer expires; or
- The move-selection timer expires.

Each expired timer counts as one missed turn.

- Track consecutive missed turns separately for each original player.
- After three consecutive missed turns, a bot takes over that player's seat.
- Any gameplay action by that player resets their missed-turn count.
- Merely reconnecting or opening the app does not reset the count.

### 6.2 Independent takeover triggers

These are independent:

- Three consecutive missed turns.
- More than 60 seconds disconnected.

The existing 60-second disconnection grace/takeover rule remains.

### 6.3 Reclaim

A connected player whose seat is bot-controlled must tap:

**"I'm back"**

This action:

- Reclaims the eligible seat.
- Resets the player's missed-turn count.
- Cancels an active abandonment countdown.
- Resumes a paused match with a fresh turn timer.

A bot action already accepted by the server stands. It is not undone.

A player who deliberately left cannot reclaim.

---

## 7. Bot behaviour

- All online bots use Normal logic.
- No random noise.
- No client-side randomness.
- The same game state must produce the same selected move.
- Java must reproduce the existing TypeScript Normal bot logic.
- Existing TypeScript function: `chooseBotMove(state, 'normal')`.
- The TypeScript function requires the current player to be marked as a bot.
- Tie-breaking selects the first move in token order.
- Java must reproduce the same decision for human-seat timeout actions, even if the original player is still represented as human.

Bots are used for:

- Move-selection timeout.
- Three consecutive missed turns.
- Disconnection takeover.
- Immediate takeover after deliberate departure.

Bots do not fill empty seats at match start.

---

## 8. Disconnection, deliberate departure and abandonment

### 8.1 Disconnection

- Disconnection grace period: 60 seconds.
- Timers continue while disconnected, unless the match is paused under the abandonment rule or during a server outage.
- Expired roll timers pass the turn.
- Expired move-selection timers use Normal bot logic.
- After more than 60 seconds disconnected, a bot takes over.
- A disconnected player may reclaim if the match is active and they have not deliberately left.

### 8.2 Deliberate departure

- Immediate permanent bot takeover.
- No reclaim is allowed.
- The player receives a loss unless the match is abandoned.

### 8.3 Abandonment conditions

A match is abandoned only under the following conditions:

**Immediate abandonment**

If every human has deliberately left, abandon immediately.

**Timed abandonment**

Otherwise, start a 60-second abandonment countdown only when:

- No connected human is controlling a seat; and
- No disconnected human remains within their 60-second grace period.

A connected player whose seat is bot-controlled does not count as controlling a seat.

### 8.4 Behaviour during abandonment countdown

- Pause the match.
- Stop all turn timers.
- Stop all bot moves.
- A reclaim cancels the countdown.
- Resume with a fresh turn timer after reclaim.

### 8.5 Server outage

Server outage time does not count toward abandonment.

After an outage:

- Restore the match if it can be safely restored.
- Apply a fresh turn timer.
- Apply a fresh 60-second disconnection grace period.
- Do not count outage time toward the abandonment countdown.

If a match cannot safely be restored, mark it `ABANDONED`.

### 8.6 Abandoned result

An abandoned match means:

- No original human receives a win.
- No original human receives a loss.
- No statistics are updated.

This applies even if a player had disconnected or idled out before abandonment.

Abandonment overrides all individual win/loss outcomes.

---

## 9. Match results and result attribution

### 9.1 Human-controlled seat wins

- The human receives a win.
- Other original humans receive losses.

### 9.2 Bot-controlled seat wins

- Display `BOT WIN`.
- Every original human receives a loss.
- Nobody receives a win.
- Match history identifies the bot win.

### 9.3 Automatic winning move for a disconnected human

If a disconnected human wins through:

- A timeout move; or
- An automatic sole legal move,

before bot takeover, the result counts as that human's win.

The player receives the human victory outcome, not a bot victory outcome.

This rule applies even though the winning move was automatically executed by the server.

### 9.4 Other result rules

- A player who disconnects and never returns receives a loss, even if their bot wins, unless the match is abandoned. The section 9.3 exception applies to a winning automatic move before takeover.
- A deliberately departed player receives a loss unless the match is abandoned.
- Abandonment overrides individual results.

---

## 10. Rematches

- After a match, the room remains open for 5 minutes to allow a rematch request.
- Any original player still in the room may request a rematch.
- Only one rematch offer may exist at a time.
- Every original player must accept within 60 seconds.
- The offer receives its full 60 seconds even if it extends beyond the five-minute room period.
- A decline ends the offer and closes the room.
- If all players do not accept within 60 seconds, the offer lapses and the room closes.
- A rematch is unavailable if any original player has left or is disconnected.
- Bot-controlled seats cannot accept on behalf of original players.
- A successful rematch receives a new match ID and fresh game state.

---

## 11. Accounts and authentication

### 11.1 Supported authentication

- Guest accounts.
- Google sign-in.
- Apple sign-in on iOS.

Apple sign-in on Android is deferred.

Email/password authentication is excluded.

### 11.2 Guest accounts

- Guest accounts are device-bound.
- An unupgraded guest account cannot be recovered after device loss, reset or replacement.
- The app must warn users about this.
- The warning must also state that upgrading with Apple does not provide Android access because Apple-created accounts work only on iOS.

### 11.3 Guest upgrade

- Guest upgrade preserves the same identity only if the provider identity is not already linked to another account.
- If the provider identity belongs to another account:
  - Do not merge accounts.
  - Do not switch silently.
  - Offer switching to the existing account.
  - Warn that current guest progress will not carry over.
  - Require explicit confirmation.
  - Allow cancellation without losing the guest account or session.

### 11.4 Account switching

- Account switching is blocked while the user is in a room or match.
- After a confirmed switch to the existing account, delete the guest account.
- Cancellation must preserve the guest account and session.
- No silent account merging or switching.

### 11.5 Sessions

- JWT access tokens.
- Rotating refresh tokens.
- Session management.
- Individual session revocation.
- Revoke all sessions on account deletion.

### 11.6 Platform messaging

Google and Apple provider names are not publicly displayed by default.

Android general notice:

**"Accounts created with Apple can only be used on iOS."**

---

## 12. Profiles and display names

- Every new online account receives a generated display name.
- Display names are editable.
- Names do not need to be unique.
- Length: 3–20 characters.
- Allowed characters: letters, numbers and spaces.
- English offensive-word filtering is included initially.
- No display-name change limit.
- Built-in avatars only.
- Custom avatar uploads are excluded from Release 1.
- Google and Apple provider names are not public by default.

---

## 13. Reporting, blocking and moderation

### 13.1 Reporting

Report categories:

1. Offensive name.
2. Cheating.
3. Abusive reactions.
4. Other.

Reports are reviewed through protected admin endpoints.

### 13.2 Blocking

- Players can block other players.
- Blocking hides the blocked player's name and reactions everywhere.
- This includes match history.
- Blocking does not prevent players from sharing a room.

### 13.3 Moderation

- A report review process is included.
- A published contact method is required.
- No in-app appeals.
- Players must use the published contact for appeals or further assistance.

---

## 14. Client version support

- The app sends its version from Release 1.
- Unsupported versions display:

**"please update"**

### Unsupported clients

An unsupported app version:

- May finish an active match if its protocol is still compatible.
- Cannot start a new match.
- Cannot join a new match.
- Can continue playing offline.

Version compatibility must be checked before allowing online operations.

---

## 15. Match history and statistics

### 15.1 History fields

Show:

- Opponents and display names.
- Player colours.
- Result.
- Date.
- Duration.
- Match ID.

Bot victories must be explicitly labelled as bot wins.

Blocked players' names and reactions must be hidden in history.

### 15.2 Statistics

Show only:

- Played.
- Won.
- Lost.

Online and offline statistics are displayed separately.

### 15.3 Statistical rules

| Outcome | Played | Won | Lost |
|---|---:|---:|---:|
| Human win | +1 for each original human | +1 for winner | +1 for other original humans |
| Bot-controlled seat win | +1 for each original human | No human win | +1 for every original human |
| Abandoned match | No update | No update | No update |

An automatic winning move for a disconnected human before bot takeover counts as that human's win.

Abandoned matches never update statistics.

---

## 16. Account deletion and privacy

Account deletion must:

- Delete profile data.
- Delete sign-in data.
- Revoke active sessions.
- De-identify retained match history and internal events.
- Retain identifiable information only where legally required.

A web-based account-deletion request path is mandatory for Release 1.

Deleting an account while in a match counts as deliberate departure; while in a lobby, it removes the player from the room.

---

## 17. Age policy

- India-first launch.
- Intended online age requirement: 18+.
- Self-declared date of birth is the proposed method.
- No identity documents are collected or stored.
- Failed age check means no online account is created.
- No retry on the same device for 24 hours.
- This age-check rule remains subject to legal review.
- Offline play requires no account or age check.

---

## 18. Match history events and operational records

Essential internal events include:

- Match creation.
- Match start and end.
- Dice rolls.
- Accepted moves.
- Automatic moves.
- Timeouts.
- Missed-turn counters.
- Takeover triggers.
- Captures.
- Finishes.
- Turn transitions.
- Disconnects.
- Reconnects.
- Bot takeover.
- Reclaim.
- Deliberate departure.
- Abandoned outcome.
- Relevant server availability events.

Retention periods remain configurable and subject to legal review.

---

## 19. Security and operations requirements

### Security

- Secure authentication.
- JWT access tokens.
- Rotating refresh tokens.
- Session management.
- Individual session revocation.
- Revoke all sessions on deletion.
- Protect private room access.
- Validate every authoritative action on the server.
- Client cannot choose dice, illegal moves, match results or timers.
- Server controls bots.
- Rate limiting for:
  - Account creation.
  - Authentication.
  - Refresh.
  - Room creation and joining.
  - Invitation operations.
  - Repeated gameplay actions.
  - Other abuse-prone exposed operations.

### Logging

Log relevant:

- Operational events.
- Security events.
- Authentication events.
- Match lifecycle events.
- Gameplay events.
- Errors.
- Server availability.

Never log secrets or authentication credentials.

### Monitoring

Monitor:

- Health and availability.
- Backend and authentication failures.
- Realtime connectivity.
- Match processing.
- Unexpected termination.
- Backup failures.
- Security incidents.

### Backups

- Production backups.
- Integrity checks.
- Recovery procedures and testing.
- Protection against unauthorized access.
- Encrypted off-server backups.

---

# PART II — ARCHITECTURE DECISIONS

## 20. Architecture style

**Approved: Modular monolith.**

Release 1 will use one backend application instance.

The backend will have the following logical modules:

1. Identity.
2. Rooms.
3. Match.
4. Pure game engine.
5. History and statistics.
6. Moderation.

Do not introduce microservices for Release 1.

The architecture must maintain clear module boundaries and avoid unnecessary coupling.

## 21. Approved technology stack

| Area | Final decision |
|---|---|
| Language | Java 25 LTS |
| Framework | Spring Boot 4.2.x |
| Database | MySQL 8.4 LTS |
| Migrations | Flyway |
| Build | Maven |
| API | REST |
| Realtime | Plain JSON WebSocket |
| Deployment | Docker |
| Hosting | One VM in an Indian region |
| Environment | Separate staging environment |
| Backups | Encrypted off-server backups |

Prefer managed MySQL if the cost allows.

Redis, microservices and external job-processing systems are not part of the initial architecture.

## 22. REST and WebSocket

Use REST and plain JSON WebSocket.

STOMP is not selected.

### REST responsibilities

Use REST for request/response operations such as:

- Authentication.
- Profile management.
- Room creation.
- Room joining.
- Leaving rooms.
- Ready status.
- Match start.
- Match history.
- Statistics.
- Reporting.
- Blocking.
- Account deletion.
- Version compatibility checks.

### WebSocket responsibilities

Use WebSocket for:

- Room updates.
- Player presence.
- Match state updates.
- Dice results.
- Accepted moves.
- Timer updates.
- Bot actions.
- Reconnection updates.
- Match completion.
- Rematch offers and responses.

### WebSocket security

- Use single-use connection tickets.
- A connection ticket must not be reusable.
- WebSocket messages use JSON.
- Realtime communication uses full authoritative state snapshots.

## 23. Authoritative match processing

All match changes must pass through one match handler.

The approved processing sequence is:

1. Receive a command.
2. Validate the command.
3. Lock the match row.
4. Validate the current match state and state version.
5. Apply the authoritative transition.
6. Save the updated state.
7. Save the corresponding events.
8. Commit state and events in one database transaction.
9. Broadcast the resulting state after the transaction commits.

Commands carry:

- A unique command ID.
- A state version.

The system must reject duplicate, stale or invalid commands.

The client cannot independently commit game state.

## 24. Persistence strategy

Approved approach:

**Current state plus event log.**

Do not implement full event sourcing.

The database stores:

- Current authoritative match state.
- Match events.
- Match participants.
- Room information.
- Timer deadlines.
- Player status.
- Match results.
- History and statistics.
- Relevant moderation and account records.

The event log supports auditing and historical review, while current state remains the primary source for continuing a match.

## 25. Timer persistence

- Turn deadlines are stored in MySQL.
- No Redis is required for Release 1.
- No separate job-processing system is required for Release 1.
- Timer processing must be safe against duplicate execution and stale deadlines.
- Timers must be recoverable after an application restart.

## 26. Concurrency and state consistency

The approved match-processing model uses:

- One central match handler.
- Match-row locking.
- State-version validation.
- Unique command IDs.
- Transactional state and event persistence.
- Broadcasting only after successful transaction commit.

This must prevent:

- Duplicate moves.
- Duplicate rolls.
- Stale actions.
- Conflicting timeout actions.
- Human and bot control conflicts.
- Reclaim overwriting an accepted bot action.
- Incorrect result attribution.

## 27. Outage recovery

After a server outage:

- Restore a match if it can be safely restored.
- Give the match a fresh turn timer.
- Give disconnected players a fresh 60-second grace period.
- Do not count server outage time toward abandonment.
- If safe restoration is impossible, mark the match abandoned.
- Abandoned matches receive no wins, losses or statistics.

## 28. Authentication architecture decisions

### Guest credentials

- Guests receive a long-lived credential.
- Store it in secure mobile storage.
- Refresh credentials using rotating refresh tokens.
- Provide a short retry window for refresh-token rotation to handle legitimate retry scenarios.

The retry window must not allow unrestricted reuse of revoked credentials.

### Account switching

- Block switching while in a room or match.
- Require explicit confirmation.
- After successful confirmation and switch, delete the old guest account.
- Cancellation preserves the guest account.

## 29. Deployment architecture

Approved initial deployment:

- Docker.
- One VM.
- Indian region.
- Separate staging environment.
- Encrypted backups stored off-server.
- Prefer managed MySQL if cost allows.

### Recovery targets

| Target | Approved value |
|---|---:|
| RPO | 5 minutes |
| RTO | 1 hour |

Production deployment must include:

- Health monitoring.
- Error logging.
- Backup monitoring.
- Recovery testing.
- Secure secrets management.
- Deployment rollback capability.

---

# PART III — LEGAL REVIEW AND LAUNCH BLOCKERS

## 30. Pending legal review

The following remain unresolved and are launch blockers, not architecture-design blockers:

1. Data retention periods.
2. Age-verification method and 18+ compliance.
3. Privacy compliance.
4. DPDP Act and DPDP Rules 2025 applicability and requirements.
5. Security and processing-log retention obligations.
6. Deletion and de-identification obligations.
7. Required privacy notice and deletion-exception wording.

The rejected 90-day retention proposal remains rejected.

No blanket one-year retention policy is approved.

Retention periods must be configurable so they can be changed after legal review without redesigning the system.

## 31. Release blockers

1. Android Internet permission:
   - Inspect `app.json`.
   - Remove `INTERNET` from `blockedPermissions`.
   - Verify that the generated Android manifest contains Internet permission.

2. Replace package ID `com.example.ludo` with the approved production package ID.

3. Configure the production invitation-link domain and fallback web page.

4. Provide a web-based account-deletion request path.

5. Resolve retention policy through legal review.

6. Resolve age-verification method through legal review.

7. Complete privacy compliance review.

8. Implement reporting, blocking, protected moderation endpoints and published contact.

9. Implement client version reporting and compatibility enforcement.

10. Complete the approved backup and recovery configuration.

---

# PART IV — EXISTING SOURCE BASELINE

## 32. Offline implementation reference

The existing TypeScript implementation remains the reference for offline rules and bot decisions.

Previously identified source files:

- `src/game/engine.ts`
- `src/game/board.ts`
- `src/game/bot.ts`
- `src/game/types.ts`
- `src/game/gameplay-timing.ts`
- `tests/engine.test.mjs`

Previously identified reference commit:

`712c96b`

Previously verified behaviour:

- `getLegalMoves`
- `applyMove`
- `passTurn`
- Stale-timeout guards using expected player and turn number.
- Offline UI automatically applies a sole legal move.
- Engine itself does not schedule timers or automatically apply sole legal moves.

The Java implementation must demonstrate parity against the TypeScript reference through automated tests.

Do not change offline gameplay to accommodate the online backend.

---

# PART V — FINAL DECISION STATUS

## 33. Approved

- Release 1 scope.
- Offline game rules and preservation.
- Private online rooms.
- Lobby and match-start rules.
- Server-authoritative gameplay.
- Online timers.
- Missed-turn handling.
- Bot takeover and reclaim.
- Abandonment and pause behaviour.
- Result attribution.
- Rematch rules.
- Authentication and guest lifecycle.
- Account switching and guest deletion.
- Profiles and display-name rules.
- Reporting and blocking.
- Match history and statistics.
- Client version support.
- Account deletion behaviour.
- Modular monolith.
- One backend instance.
- Java 25 LTS.
- Spring Boot 4.2.x.
- MySQL 8.4 LTS.
- Flyway.
- Maven.
- REST and plain JSON WebSocket.
- Single-use WebSocket connection tickets.
- Full state snapshots.
- Central match handler.
- Row locking.
- State versions and unique command IDs.
- Current state plus event log.
- MySQL timer deadlines.
- No Redis, event sourcing or job system.
- Outage recovery rules.
- Guest credential strategy.
- Docker deployment on one Indian-region VM.
- Separate staging.
- Encrypted off-server backups.
- RPO 5 minutes.
- RTO 1 hour.
- Preference for managed MySQL if cost allows.

## 34. Pending legal review

- Retention periods.
- Age verification.
- Privacy compliance.
- Required privacy disclosures and deletion exceptions.

These are launch blockers.

## 35. No unresolved product decisions remain in this decision record

All previously open product items have been resolved by the final decisions, including:

- Display-name character rules.
- Offensive-word filter language.
- Report categories.
- Report review approach.
- Blocking behaviour.
- Expired-room message.
- Room-code reuse.
- Creator transfer failure.
- Failed age-check retry.
- Rematch offer concurrency.
- Bot-win history presentation.
- Statistics presentation.
- Unsupported-client behaviour.

The legal-review items remain pending, but they do not reopen the approved product or architecture decisions.

---

# FINAL AUTHORIZATION STATUS

**Product specification: APPROVED**

**Architecture: APPROVED**

**Architecture discussion: CLOSED**

**Legal review: PENDING**

**Implementation: NOT YET AUTHORIZED**

No source code, repository files, database migrations, application modules or deployment configuration may be modified based solely on this decision record.

The next activity must be a separate implementation-planning step, followed by explicit authorization to begin implementation.

---

# PART VI — FINAL SECURITY AND RELIABILITY CLARIFICATIONS

The decisions in this part are approved additions to and clarifications of
the preceding sections. Where an earlier general statement conflicts with
this part, this part controls. These clarifications do not authorize
implementation.

## 36. Transport and database network security

- All external API traffic must use HTTPS.
- All WebSocket traffic must use WSS.
- MySQL must not be publicly reachable.

## 37. Apple token revocation

- For Apple-linked accounts, the server must securely retain a revocable
  Apple token from the first Apple sign-in, using secure storage suitable
  for credentials.
- When an Apple-linked account is deleted, the server must use Apple's
  token-revocation API to revoke the stored Apple token.
- If no usable token is available or revocation cannot be completed,
  account deletion must still complete. The revocation failure or
  unavailability must be recorded for operational follow-up without
  recording the token or other credentials.

## 38. Administrator access

- Admin accounts cannot self-register.
- Only the owner may create or revoke admin accounts.
- Player sign-in never grants admin privileges.
- Admin access requires separate authentication and authorization from
  ordinary player access.
- Administrative actions must be audited.

## 39. Transport connections and active participation

- An account may participate in only one active room or match at a time.
- If a new authenticated WebSocket connection is established for that
  account, it replaces the previous WebSocket connection.
- The previous connection must no longer be able to issue commands.
- Replacing a WebSocket connection does not itself revoke the account's
  authentication session, transfer a seat, or alter match state.
- A creator-removed player cannot rejoin that same room.
- Unsupported clients cannot request or accept a rematch.

## 40. Creator departure from a lobby

If the room creator deliberately leaves or deletes their account while
the room is in the lobby, ownership transfers to the earliest-joined
currently connected player. If no eligible connected player exists, the
room closes.

This rule is distinct from the existing 60-second creator-disconnection
transfer rule.

## 41. Guest credential lifetime

Guest credentials have no inactivity-based expiry in Release 1. They
remain revocable. This policy must be revisited after legal review.

The existing device-bound guest warning remains mandatory. It must also
state that losing the guest session means losing the guest account.

## 42. Outage treatment of lobby and rematch timers

- Time spent during a server outage does not count toward lobby inactivity
  expiry or rematch-offer acceptance timers.
- On recovery, an active rematch offer restarts with its full 60-second
  acceptance period.
- The absolute two-hour maximum lobby lifetime remains unchanged and is
  not extended by an outage.

## 43. Command idempotency and lifecycle commands

- Check command identity/idempotency before rejecting a command for a
  stale state version.
- A duplicate command returns the current authoritative state and must
  not apply its action again.
- "I'm back" and deliberate-leave commands are evaluated against current
  authoritative eligibility and command identity. An older client state
  version alone does not cause rejection; current eligibility must still
  be satisfied.
- Other commands continue to require valid current state versions.

## 44. Invitation token uniqueness

Each room invitation link must contain a unique per-room invitation
token separate from the room code. Reusing a room code must never make
an earlier room's invitation link valid again.

## 45. Match restoration after possible data loss

If a match is restored from backup and committed actions may have been
lost, that match is unsafe to resume and must be marked `ABANDONED`.
Apply the already-approved abandoned-match result and statistics rules.

## 46. Turn timer after outage recovery

Following outage recovery, if the match is safe to restore, the current
turn's decision timer begins when the current player reconnects or when
60 seconds have elapsed after recovery, whichever occurs first. The
fresh 60-second disconnection grace period applies. If the match cannot
be safely restored, it must be marked `ABANDONED`.

## 47. Guest web account-deletion verification

Guests may request account deletion through the required web-based
deletion path using a one-time verification code generated in the app.
A guest who has lost the device must use the published support contact
for account-deletion assistance.

## 48. Refresh-token rotation and retry protocol

- The app creates a unique ID for each refresh request and securely
  persists that ID before sending the request.
- A retry using the same old refresh token and the same request ID must
  return the same rotation result until the replacement refresh token is
  first successfully used.
- Any other reuse of the old refresh token revokes the affected session.
- The server binds the request ID to the relevant session and old-token
  identity. A request ID cannot be reused with a different old token.
- The server securely retains enough information to return the exact
  same replacement result for a legitimate retry. It must not log the
  token or response secret.
- Once the replacement token is first used, the old token is no longer
  accepted, including with the original request ID.
- The guest warning must explicitly state that losing the session means
  losing the guest account.

## 49. WebSocket connection tickets and command authorization

- WebSocket connection tickets are single-use.
- Tickets expire after 30 seconds.
- Tickets are bound to the account and session for which they were issued.
- Room access and current seat eligibility must be checked on every
  command; possession of a connection ticket does not grant permanent
  room authorization.

## 50. Security and reliability test coverage

Automated tests must cover:

- TypeScript/Java game-rule and bot parity.
- Timer expiry and timer recovery.
- Concurrent, duplicate and stale commands.
- Reconnection and reclaim.
- Refresh-token rotation, legitimate retry and token reuse.
- WebSocket ticket expiry, replay and account/session binding.
- Room and seat authorization.
- Flyway migrations against the supported MySQL version.

Use repeatable clocks and dice in tests. Database integration tests must
use real MySQL through Testcontainers.

## 51. Server-side dice generation

The server must generate dice outcomes using a cryptographically secure
random source. Clients must never supply or select authoritative dice
outcomes.

## 52. Existing source reference

`LudoGame` commit `712c96b` is the reference baseline for existing
TypeScript gameplay and Normal bot behaviour. The Java implementation
must be tested against that reference. Offline gameplay must not be
changed to accommodate the online backend.

