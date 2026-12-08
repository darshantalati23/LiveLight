# LiveLight

A browser-based buzzer and scoreboard for quizzes and live competitions. Phones are the buzzers; the host runs the desk; a projector shows the room what is happening.

**This is a frontend prototype.** There is no backend. A local mock stands in for the server and synchronises tabs of one browser. It does not connect different devices.

## Run it

Needs Node 22.12 or newer.

```bash
cd web
npm install
npm run dev        # http://localhost:5173
npm test           # competition rules
npm run build      # type-check and production build
npm run preview    # serve the build
```

## Try a whole event (about five minutes)

1. Open `/create`, type a name, press **Create and open lobby**.
2. Demonstration players join by themselves.
3. Open `/join/<CODE>` **in a new tab** and join under your own name. Each new tab is a separate player.
4. Optionally open `/display/<CODE>` in a third tab.
5. In the host tab: **Start competition**, then **A** to open the buzzer.
6. Buzz from the player tab. Demo players press after about three seconds, so you can win.
7. Judge with **C** (correct) or **X** (incorrect). **N** moves on.
8. Open `/dev/scenarios` to drop your player's connection and restore it.
9. **Finish…** in the host header, then open the report and replay.

If the phone view is what you want to judge, use your browser's device toolbar at 360 or 390 px.

## Addresses

| Address | What it is |
|---|---|
| `/` | Join by code, create, practise |
| `/create` | Quick play and advanced event setup |
| `/host/:code` | Lobby, then control desk, then results |
| `/cohost/:code/:token` | Invited co-organiser, limited by permission |
| `/join/:code`, `/play/:code` | Participant |
| `/display/:code` | Projector |
| `/watch/:code` | Spectator, read-only |
| `/workspace`, `/recover` | Event list, templates, guest recovery |
| `/reports/:code`, `/replay/:code` | After the event |
| `/admin` | Platform operations (not hosting) |
| `/design` | Design directions, wireframes, system, state gallery, future modes |
| `/dev/scenarios` | **Development builds only.** Failure injection |

Seeded demo codes: `QUEST` (open, teams), `PASS7` (passcode `tiger`), `FULL7` (full), `SHUT7` (entries closed), `PAST7` (expired), `KT9MX` and `R4WCE` (finished, for reports).

## What is real, simulated, or only a concept

| | |
|---|---|
| **Implemented** | The screens and interactions above; classic, ranked and rebound modes; teams and team buzz policies; stages and qualification; timers; practice rounds; participant moderation; append-only scoring with undo; co-host permissions; CSV and JSON export; replay |
| **Simulated** | The server (browser storage plus a pure rules engine), multi-tab sync, network delay and failures, demonstration players, connection state, guest recovery, administrator data |
| **Concept only** | Rapid-fire and reaction challenge (run locally, not tied to a room), multiple choice, polling, knockout, registered accounts, PDF export (browser print), abuse events, service health |

Nothing has been user-tested or audited with assistive technology.

## Structure

```
src/
  domain/       types and competition rules (pure, tested)
  services/     CompetitionService interface, hooks, and the local mock
  design/       tokens, base styles, components
  components/   shared UI
  features/     one folder per experience
docs/design/    architecture, rationale, screen inventory, handoff
docs/           the two research reports that informed the design brief
```

## Documents

- [Information architecture](docs/design/information-architecture.md)
- [Design rationale and quality review](docs/design/design-rationale.md)
- [Screen inventory](docs/design/screen-inventory.md)
- [Frontend handoff](docs/design/handoff.md)

Fonts: Archivo and IBM Plex Mono (SIL Open Font License), installed through Fontsource. The design-direction mock-ups also load IBM Plex Sans, Bricolage Grotesque, Newsreader and Instrument Sans.
