# Game Rules

This document records only rules established by `DECISIONS.md` and the
existing `LudoGame/src/game/` implementation. It does not change offline
gameplay. Online play is server-authoritative and follows these rules.

## Board and movement

Source: `DECISIONS.md`, sections 2 and 4; TypeScript parity sources:
`LudoGame/src/game/engine.ts` and `LudoGame/src/game/board.ts`.

- A game has 2–4 players, each with four tokens.
- The shared track has 52 positions, followed by five private home-lane
  positions. Position 57 is finished; `-1` means the yard.
- Start indices: Red 0, Blue 13, Yellow 26, Green 39.
- Safe shared-track indices are 0, 8, 13, 21, 26, 34, 39 and 47.
- A six enters a yard token at step 0. A move past step 57 is illegal.
- A single opposing token on an unsafe shared-track square is captured and
  returned to its yard.
- Two or more opposing tokens stacked on a square are protected. Tokens do
  not block movement. Own tokens are never captured.
- Home lanes are private and cannot be captured. Finishing requires an exact
  roll.
- A six, capture or finish grants one extra roll; bonuses from a single move
  do not stack. A six with no legal move still grants another roll.
- The third consecutive six forfeits the turn; earlier moves remain.
- The first player to finish all four tokens wins.

The engine produces legal moves in player token order. A move contains the
token ID, source and destination steps, shared-track destination (if any),
captured token IDs and whether the token finishes.

## Online turn and timeout rules

Source: `DECISIONS.md`, sections 5–9.

- A roll and a required token selection each have a 30-second decision timer.
- A roll timeout passes the turn. A sole legal move is applied automatically.
- A move-selection timeout uses deterministic Normal bot logic.
- Three consecutive missed timers or more than 60 seconds disconnected
  independently trigger bot takeover.
- A connected player may explicitly reclaim an eligible bot-controlled seat
  with “I'm back”. A bot action already accepted remains in effect.
- Deliberate departure is permanent bot takeover and cannot be reclaimed.
- During the 60-second abandonment countdown, the match and its timers/bot
  actions pause. Reclaim cancels the countdown and starts a fresh turn timer.
- Outage time is excluded from abandonment; a safely restored match gets a
  fresh decision timer and disconnection grace period. A match with possible
  lost committed actions is abandoned.
- If all humans deliberately leave, the match is immediately abandoned.
  Otherwise, the countdown starts only when no connected human controls a
  seat and no disconnected human remains within the grace period.
- An abandoned match produces no human win/loss and does not update stats.
- A bot-controlled seat win is labelled `BOT WIN`; each original human gets
  a loss and no human gets a win.
- A disconnected human's automatic winning move before takeover counts as
  that human's win.

## Normal bot

Source: `DECISIONS.md`, section 7 and 52; parity source:
`LudoGame/src/game/bot.ts`, `chooseBotMove(state, 'normal')`.

- All online bot actions use Normal behavior.
- Selection is deterministic for the same state and legal-move ordering.
- The Normal scoring policy considers progress, captures, finishing, entry,
  home-lane entry, development of multiple tokens, safe squares, escaping
  threats and exposure to threats.
- Ties select the first legal move, which is token order.
- There is no random noise for authoritative Normal selection.

## Important distinction

The TypeScript game engine does not schedule server timers and does not
automatically apply a sole legal move; those are online-server policies.
Offline timing and automatic-move UX must remain unchanged.

