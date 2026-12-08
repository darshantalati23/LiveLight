# LiveLight

A browser-based buzzer and scoreboard for quizzes and live competitions. Phones are the buzzers; the host runs the desk; a projector shows the room what is happening.

The server decides who was first, inside a PostgreSQL transaction. Scores survive a restart, and a phone that drops out comes back to the right state.

Java 21, Spring Boot, PostgreSQL, WebSocket, React, TypeScript.

## Run everything

With Docker:

```bash
docker compose up --build --wait
```

Open http://localhost:8000. Phones on the same Wi-Fi use `http://<this computer's address>:8000`. Data is kept in a Docker volume. To change ports or the password, copy `.env.example` to `.env` first.

## Run it for development

Needs Java 21, Node 22.12 or newer, and PostgreSQL. `docker compose up db --wait` starts one on port 5433.

```bash
cd server
export LIVELIGHT_DB_URL=jdbc:postgresql://localhost:5433/livelight
export LIVELIGHT_DB_PASSWORD=local-only
export LIVELIGHT_SECURE_COOKIES=false
./mvnw spring-boot:run      # http://localhost:8080, applies migrations on start
```

```bash
cd web
npm install
npm run dev                 # http://localhost:5173, passes /api to the server
```

In PowerShell, write `$env:LIVELIGHT_DB_URL = "..."` and `.\mvnw.cmd spring-boot:run`.

Migrations are in `server/src/main/resources/db/migration`. Flyway applies new ones at every start. Never edit one that has been released; add the next number.

| Variable | Default | |
|---|---|---|
| `LIVELIGHT_DB_URL`, `_DB_USER`, `_DB_PASSWORD` | local `livelight`, no password | PostgreSQL |
| `PORT` | 8080 | |
| `LIVELIGHT_SECURE_COOKIES` | `true` | `false` only for plain HTTP |
| `LIVELIGHT_ALLOWED_ORIGINS` | empty | Extra page origins, comma-separated |
| `LIVELIGHT_BEHIND_PROXY` | `false` | Trust `X-Real-IP`. Only if a proxy that sets it is the only way in |

## Play a round

1. Open `/create`, type a name, press **Create and open lobby**. Keep the recovery key.
2. On two other devices (or a private window and another browser), open `/join/<CODE>`. One browser is one player.
3. Open `/display/<CODE>` on the projector.
4. **Start competition**, then **A** opens the buzzer. Judge with **C** or **X**. **N** moves on.

## Demonstration mode

`cd web && npm run demo` runs the original browser-only simulation, with simulated players and no server. It is a separate build: the live app contains none of it and never falls back to it. There, each tab is a player, `QUEST` is a ready-made room, and `/dev/scenarios` fakes failures.

| | Live | Demonstration |
|---|---|---|
| Classic buzzer, practice, reopening, scoring, undo, timers, pause, big screen, spectators, recovery, standings CSV | Yes | Yes |
| Teams, member/captain/selected-player eligibility, Ranked and Rebound, stages and qualification | Yes | Yes |
| Co-organisers, detailed reports, replay, templates, admin screens, design lab | No | Yes |
| Rapid-fire and reaction-time modes | Planned | Design lab concepts |

For a team or multi-stage event, choose **Advanced event** on the creation page. Use **Teams** in the lobby to assign players and select captains. Use **Stages** to edit upcoming rules and confirm qualifiers once a stage finishes. Team assignment closes at event start. The host can correct scores from the score history.

The [manual acceptance checklist](docs/manual-acceptance-testing.md) is for the hosted release.

## Tests

```bash
cd web && npm test
cd server && ./mvnw verify
```

Browser tests, databases and what each test proves: [docs/testing.md](docs/testing.md).

## Layout

```
server/   Spring Boot, one package per responsibility
web/      React app; services/live is the real client, services/mock the simulation
docs/     how it works and why
```

## Documents

- [Product requirements](docs/prd.md) · [Architecture](docs/architecture.md) · [Decisions](docs/adr)
- [Rules and states](docs/domain-and-state-machine.md) · [Fairness](docs/fairness-model.md) · [Database](docs/database-design.md)
- [REST API](docs/api-contract.md) · [WebSocket protocol](docs/ws-protocol.md) · [Security](docs/security-model.md)
- [Testing](docs/testing.md)
- Design: [principles](docs/design/ux-principles.md), [rationale](docs/design/design-rationale.md), [information architecture](docs/design/information-architecture.md), [screens](docs/design/screen-inventory.md), [frontend guide](docs/design/handoff.md)

Fonts: Archivo and IBM Plex Mono (SIL Open Font License), through Fontsource. The design lab also loads IBM Plex Sans, Bricolage Grotesque, Newsreader and Instrument Sans.
