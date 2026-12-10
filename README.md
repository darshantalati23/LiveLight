# LiveLight

A browser-based buzzer and scoreboard for quizzes and live competitions. Phones are the buzzers; the host runs the desk; a projector shows the room what is happening.

The server decides who was first, inside a PostgreSQL transaction. Scores survive a restart, and a phone that drops out comes back to the right state. The server can run as several identical replicas behind one nginx; a replica that crashes takes nothing with it.

Java 21, Spring Boot, PostgreSQL, Redis, WebSocket, React, TypeScript.

## Run everything

With Docker:

```bash
docker compose up --build --wait
```

Open http://localhost:8000. Phones on the same Wi-Fi use `http://<this computer's address>:8000`. Data is kept in a Docker volume. To change ports or the password, copy `.env.example` to `.env` first.

Three server replicas instead of one: `SERVER_REPLICAS=3 docker compose up --build --wait` (in PowerShell, `$env:SERVER_REPLICAS=3` first). How it works, and how to kill one and watch the rest carry on: [deployment](docs/deployment.md#one-replica-or-three).

With Prometheus and Grafana as well: `docker compose --profile monitoring up --build --wait`, then open http://127.0.0.1:3000 for the dashboards and http://127.0.0.1:9091 for Prometheus. Both listen on this machine only. What each metric and alert means, and how to trace a slow buzz: [observability](docs/observability.md).

Anyone can create an account on a local copy. For the administrator console, set `LIVELIGHT_ADMIN_SETUP_CODE` in `.env` (20 characters or more), start again, and use it once at `/account/admin-setup`.

To put LiveLight on the internet, follow [docs/deployment.md](docs/deployment.md). There is no hosted copy yet.

## Run it for development

Needs Java 21, Node 22.12 or newer, PostgreSQL and Redis. `docker compose up db --wait` starts PostgreSQL on port 5433; for Redis, `docker run -d -p 127.0.0.1:6379:6379 redis:8-alpine`. Without Redis the server still works on its own, saying on every screen that updates may lag.

```bash
cd server
export LIVELIGHT_DB_URL=jdbc:postgresql://localhost:5433/livelight
export LIVELIGHT_DB_PASSWORD=local-only
export LIVELIGHT_SECURE_COOKIES=false
export LIVELIGHT_REGISTRATION=open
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
| `LIVELIGHT_REDIS_URL` | `redis://localhost:6379` | Redis |
| `LIVELIGHT_DB_POOL` | 10 | Database connections per replica |
| `LIVELIGHT_REPLICAS` | 1 | How many replicas share the limits while Redis is down |
| `LIVELIGHT_INSTANCE` | the host name | This replica's name in logs, metrics and the console |
| `PORT` | 8080 | |
| `LIVELIGHT_MANAGEMENT_PORT` | 9090 | Health and Prometheus metrics, on a listener of its own. Never publish it |
| `LIVELIGHT_SECURE_COOKIES` | `true` | `false` only for plain HTTP |
| `LIVELIGHT_ALLOWED_ORIGINS` | empty | Extra page origins, comma-separated |
| `LIVELIGHT_BEHIND_PROXY` | `false` | Trust `X-Real-IP`. Only if a proxy that sets it is the only way in |
| `LIVELIGHT_REGISTRATION` | `invite` | Who may create an account: `open`, `invite` or `closed` |
| `LIVELIGHT_GUEST_ROOMS` | `true` | Whether people without an account may host |
| `LIVELIGHT_ADMIN_SETUP_CODE` | empty | Creates the first administrator, once |
| `LIVELIGHT_VERSION` | `development` | Shown in the console |

## Play a round

1. Open `/create`, type a name, press **Create and open lobby**. Keep the recovery key.
2. On two other devices (or a private window and another browser), open `/join/<CODE>`. One browser is one player.
3. Open `/display/<CODE>` on the projector.
4. **Start competition**, then **A** opens the buzzer. Judge with **C** or **X**. **N** moves on.

## What works where

| | Live | Demonstration |
|---|---|---|
| Classic, Ranked and Rebound, practice, scoring, undo, timers, pause, big screen, spectators, recovery | Yes | Yes |
| Teams, captain and selected-player rules, stages and qualification | Yes | Yes |
| Hosting without an account | Yes | Yes |
| Accounts, Your events on any device, saving a guest event to an account | Yes | Preview |
| Templates, using an event again | Yes | Yes |
| Co-hosts with their own permissions, removed at once | Yes | Simulated, no security |
| Reports, replay, CSV and JSON downloads | Yes | Yes |
| Administrator console, settings, suspension, audit history | Yes | Sample data |
| Design lab, failure scenarios, simulated players | No | Yes |
| Several server replicas, shared presence and limits, recovery through another replica | Yes | No |
| Rapid-fire and reaction-time modes | No | Concepts |

`cd web && npm run demo` runs the demonstration: a simulation inside the browser, with no server. It is a separate build. The live app contains none of it and never falls back to it. There, each tab is a player, `QUEST` is a ready-made room, and `/dev/scenarios` fakes failures.

For a team or multi-stage event, choose **Advanced event** on the creation page. Use **Teams** in the lobby to assign players and select captains. Use **Stages** to edit upcoming rules and confirm qualifiers once a stage finishes. Team assignment closes at event start. The host can correct scores from the score history.

## Share the work

- **Crew**, in the lobby or at the desk, makes an invitation for a Quizmaster, Scorekeeper, Assistant or your own mix. It works once, within 24 hours. Only the host can finish the event or manage the crew.
- **Your events** lists everything saved to your account, with reports, replay, templates and "use again".

The [manual checklist](docs/manual-acceptance-testing.md) starts with a 30 to 45 minute walkthrough on real phones. Nobody has done it yet.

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
deploy/   hosted staging: HTTPS, backup, restore, check
bench/    the load and correctness harness behind docs/performance-results.md
docs/     how it works and why
```

## Documents

- [Product requirements](docs/prd.md) · [Architecture](docs/architecture.md) · [Decisions](docs/adr)
- [Rules and states](docs/domain-and-state-machine.md) · [Fairness](docs/fairness-model.md) · [Database](docs/database-design.md)
- [REST API](docs/api-contract.md) · [WebSocket protocol](docs/ws-protocol.md) · [Security](docs/security-model.md)
- [Testing](docs/testing.md) · [Manual checklist](docs/manual-acceptance-testing.md) · [Deployment and operations](docs/deployment.md)
- [Observability](docs/observability.md) · [Performance design](docs/performance.md) · [Benchmarking](docs/benchmarking.md) · [Results](docs/performance-results.md) · [Audit resolution](docs/audit-resolution.md)
- Design: [principles](docs/design/ux-principles.md), [rationale](docs/design/design-rationale.md), [information architecture](docs/design/information-architecture.md), [screens](docs/design/screen-inventory.md), [frontend guide](docs/design/handoff.md)

Fonts: Archivo and IBM Plex Mono (SIL Open Font License), through Fontsource. The design lab also loads IBM Plex Sans, Bricolage Grotesque, Newsreader and Instrument Sans.
