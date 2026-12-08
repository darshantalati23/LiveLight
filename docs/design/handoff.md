# Frontend handoff

## The boundary

UI code depends on [`CompetitionService`](../../web/src/services/competitionService.ts) and the types in [`domain/types.ts`](../../web/src/domain/types.ts). The binding is one line, `export const service = mockService` in `services/hooks.ts`.

Not yet behind that interface, and to be removed or replaced when the real client arrives:

| Import | Used by |
|---|---|
| `services/mock/demoPlayers` | Host page (simulated contestants) |
| `services/mock/store` fault flags | `hooks.useLink`, report and replay "history unavailable" |
| `services/mock/mockService.normaliseCode` | Pages reading codes from the URL. Move to `domain/` |
| `services/mock/seed` names | State gallery fixtures |

## Suggested Spring Boot surface

| Client call | Transport |
|---|---|
| `createEvent` | `POST /api/rooms` |
| `preview` | `GET /api/rooms/{code}/preview` |
| `recover` | `POST /api/rooms/{code}/recover` |
| `listEvents` | `GET /api/events` (authenticated or guest-session scoped) |
| `platform`, `setPlatform` | `GET`, `PUT /api/admin/platform` |
| `send(code, command)` | WebSocket send to `/app/rooms/{code}/commands`, acknowledged per command |
| `subscribe`, `getSnapshot` | WebSocket subscription; snapshot on connect, then updates |
| `leave` | Replaced by server-side disconnect detection and heartbeats |

## What the server must own

The mock does these in the browser. None of them may be trusted from a client.

1. **Arbitration.** Order buzzes by server receipt, on a single serialised path per room.
2. **Idempotency.** `buzz` and `judge` carry `question` and `attempt`; reject stale or repeated ones. Add a client command id for retries.
3. **Authorisation.** Derive the actor from the session, never from the payload. Reproduce `MODERATOR_NEEDS` in `engine.ts`.
4. **Timers.** The server expires them. Send `endsAt` with server time so clients can correct clock skew; the prototype assumes one clock.
5. **Presence**, including the host's (`hostAway`).
6. **Projections per role.** The mock gives every tab the whole `Room`. A participant must never receive `recoveryKey`, `passcode`, organiser `token`s or other people's private data.
7. **Credentials.** Hash passcodes and recovery keys; rate-limit joins and passcode attempts; sign and expire invitation tokens.
8. **Input.** Validate and filter display names; clamp numbers. Escape formula characters in CSV (see `exports.ts`).
9. **Retention and audit.**

## Command lifecycle in the UI

```
press ──▶ pending ("Sending…") ──▶ acknowledged: new snapshot arrives
                              └──▶ rejected: RejectionCode ──▶ REJECTIONS[code] (what happened, what next)
offline ──▶ nothing is sent; last snapshot is frozen ──▶ recovering ──▶ fresh snapshot
```

The UI never applies a change optimistically.

## Rules engine

[`domain/engine.ts`](../../web/src/domain/engine.ts) is `(room, command, actor, now) → result`, with no side effects. [`engine.test.ts`](../../web/src/domain/engine.test.ts) is the behavioural specification to port. `domain/selectors.ts` derives eligibility, standings and ranks.

## Reusable components

| Component | Where | Notes |
|---|---|---|
| `SignalBar` | `components/ui` | tone `off, go, hold, stop, ink`; `progress` drains it |
| `Button`, `Key` | `components/ui` | `Key` is the desk control; `hint` is its shortcut |
| `Field`, `Check`, `Segmented`, `Dialog`, `Notice`, `Empty` | `components/ui` | Native controls and `<dialog>` |
| `StandingsList` | `components/ui` | Shared ranks, cut line, highlight |
| `Status`, `ParticipantStatusLabel` | `components/ui` | Shape plus word |
| `Buzzer` | `features/play` | faces `idle, live, sending, mine, right, locked, nolink` |
| `ParticipantScreen` + `participantView` | `features/play` | View is pure; screen is presentational |
| `DisplayScreen` | `features/display` | Container units; also the host's preview |
| `Desk` | `features/host` | Reads `HostContext`; render it with any room |
| `ScoreChart` | `features/workspace` | Three coloured series at most, table alternative |

Tokens are in `design/tokens.css`.
