# Testing

| What | Command | Needs |
|---|---|---|
| Types | `cd web && npm run typecheck` | Node 22.12+ |
| Rules, views, live client | `cd web && npm test` | Node |
| Server, unit and PostgreSQL | `cd server && ./mvnw verify` | Java 21, and Docker or your own database |
| Server, unit only | `./mvnw test "-Dtest=BuzzRulesTest,TimerTest,DisplayNameTest,StandingsTest"` | Java 21 |
| Browsers | `cd web && npx playwright install chromium && npm run e2e` | Java 21, the server jar, a database |

GitHub Actions runs all of them, and starts `compose.yaml`, on every push.

## A database for the tests

The server tests start PostgreSQL 18 with Testcontainers. Without Docker, point them at an empty database. **They delete everything in it.**

```
LIVELIGHT_TEST_DB_URL=jdbc:postgresql://localhost:5432/livelight_test
```

They never fall back to H2 or a mock: the row lock, the conditional update and the unique constraints are what is being tested.

The browser tests start the real server jar (`./mvnw package -DskipTests` first) against `LIVELIGHT_DB_URL`, with `LIVELIGHT_DB_USER` and `LIVELIGHT_DB_PASSWORD`. They only add rooms.

## Where each rule is tested

| Rule | Test |
|---|---|
| One winner from 50 simultaneous presses over real sockets, five rounds, with retries | `ArbitrationTest` |
| The database refuses a second winner even without the room lock | `ArbitrationTest` |
| Two judgements at once score once; a crowded room does not block another; the last seat is sold once | `ArbitrationTest` |
| Early, late, stale, repeated and conflicting commands; corrections; practice; timers with the host away; failed writes; restart | `CompetitionTest` |
| Impersonation, wrong and expired credentials, a host replaced mid-request, other rooms, approval, full, locked, hidden scores in HTTP and WebSocket payloads | `AccessTest` |
| Reconnecting, resending, silent links, clock difference | `roomConnection.test.ts` |
| A whole event in separate browsers, an offline phone, a killed server, recovery on another device | `e2e/live.spec.ts` |
| No sideways scrolling at 360, 390, 768, 1024, 1366 and 1440 px | `e2e/live.spec.ts` |
| Demonstration: classic, ranked, rebound, reconnection, projector | `e2e/demo.spec.ts` |
| Live Ranked order and exclusive deadline, Rebound team exclusions, team policies, qualification and stage-local reversals | `AdvancedCompetitionTest` |
| 50 simultaneous team members in Classic and Ranked, in addition to the five individual trials | `ArbitrationTest` |
| Flyway upgrades a V1 room with a resolved attempt, score and reversal in a separate schema | `CompetitionMigrationTest` |
| Live Ranked, team Rebound and a three-stage competition across independent contexts | `e2e/live.spec.ts` |

The suite defaults to Chromium. Run `npx playwright install firefox webkit` and set `LIVELIGHT_BROWSER=firefox` or `LIVELIGHT_BROWSER=webkit` for the other engines. Set `LIVELIGHT_TEST_JAR` when testing a separately built jar, for example one copied from the Compose server. The backend helper binds port 18080, and Vite previews bind ports 4173 and 4174. Run one browser suite at a time.

## What this does not show

- The 50-player test checks correctness under contention on one machine. It is not a load or scalability benchmark.
- Playwright uses desktop browser binaries with phone-sized windows. Its WebKit run is distinct from Safari on a physical Apple device.
- Hosted tests with physical phones, projectors, venue networks and assistive technology remain in the [manual acceptance checklist](manual-acceptance-testing.md).
