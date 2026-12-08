# Frontend guide

## The boundary

Screens depend on [`CompetitionService`](../../web/src/services/competitionService.ts) and [`domain/types.ts`](../../web/src/domain/types.ts). `main.tsx` binds one of two implementations when the app is built:

| | Live | Demonstration |
|---|---|---|
| Command | `npm run dev`, `npm run build` | `npm run demo`, `npm run build:demo` |
| Code | `services/live` | `services/mock` |
| Truth | The server | A rules engine in browser storage |

`services/live/protocol.ts` turns the server's messages into the `Room` the screens already used. Parts a role is not sent are left empty.

`isDemo` hides controls the server does not support. `app/DemoRoutes.tsx` and `app/LiveRoutes.tsx` hold the pages that differ, and only one of them is in each build.

Organiser pages (account, events, report, replay, console) are ordinary requests through `services/live/api.ts`: `request` for actions, `useLoad` for reading, `useAccount` for who is signed in. They do not touch `CompetitionService`. A co-host's desk is the host desk with `can(permission)` deciding which controls exist.

The live desk reuses Signal Desk's queue, controls, people table, team list and stage panels. A Ranked capture displays a queue and countdown with judgement enabled after closure. Rebound shows exclusions and earlier attempts. Team self-selection appears on the phone in the lobby when enabled. Participant lockout copy comes from the server's eligibility projection. Public scenes use the server's team names, stage status and permitted scores.

## Command lifecycle in the UI

```
press ──▶ pending ("Sending…") ──▶ acknowledged: new snapshot arrives
                              └──▶ rejected: RejectionCode ──▶ REJECTIONS[code] (what happened, what next)
offline ──▶ nothing is sent; last snapshot is frozen ──▶ recovering ──▶ fresh snapshot
```

What is resent after a lost connection is in [ws-protocol.md](../ws-protocol.md).

The UI never applies a change optimistically.

## Rules engine

[`domain/engine.ts`](../../web/src/domain/engine.ts) runs the demonstration only: `(room, command, actor, now) → result`, with no side effects. The server has its own rules in Java. `domain/selectors.ts` serves both.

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
