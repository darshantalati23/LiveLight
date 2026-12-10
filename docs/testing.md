# Testing

| What | Command | Needs |
|---|---|---|
| Types | `cd web && npm run typecheck` | Node 22.12+ |
| Rules, views, live client | `cd web && npm test` | Node |
| Server, unit and PostgreSQL | `cd server && ./mvnw verify` | Java 21, and Docker or your own database |
| Server, unit only | `./mvnw test "-Dtest=BuzzRulesTest,TimerTest,DisplayNameTest,StandingsTest"` | Java 21 |
| Browsers | `cd web && npx playwright install chromium && npm run e2e` | Java 21, the server jar, a database, Redis |
| Three replicas in browsers | See [below](#three-replicas-in-a-browser) | Docker |
| Measurements | `node bench/measure.mjs http://localhost:8000` | Node 22, a running Compose setup. See [benchmarking](benchmarking.md) |
| Alert rules | `docker run --rm -v "$PWD/deploy/monitoring/prometheus:/p:ro" --entrypoint promtool prom/prometheus:v3.5.0 test rules /p/alerts.test.yml` | Docker |

GitHub Actions runs all of them on every push, with Chromium, Firefox and WebKit. WebKit skips the demonstration and the lost-phone test, because Playwright cannot cut its sockets. It also starts three replicas with Compose and plays the distributed browser test against them, starts `compose.yaml`, rehearses the hosted setup with HTTPS, a backup and a restore, and looks for known vulnerabilities in what ships (`npm audit`, and OSV-Scanner on the server jar).

## A database for the tests

The server tests start PostgreSQL 18 and Redis 8 with Testcontainers. Without Docker, point them at an empty database and a Redis of their own. **They delete everything in both.**

```
LIVELIGHT_TEST_DB_URL=jdbc:postgresql://localhost:5432/livelight_test
LIVELIGHT_TEST_REDIS_URL=redis://localhost:6379
```

They never fall back to H2 or a mock: the row lock, the conditional update and the unique constraints are what is being tested.

The browser tests start the real server jar (`./mvnw package -DskipTests` first) against `LIVELIGHT_DB_URL`, with `LIVELIGHT_DB_USER` and `LIVELIGHT_DB_PASSWORD`, and Redis at `LIVELIGHT_REDIS_URL` (default `redis://localhost:6379`). They add rooms and accounts, including an administrator with a known password, so never point them at a database that is reachable by others.

## Where each rule is tested

| Rule | Test |
|---|---|
| One winner from 50 simultaneous presses over real sockets, five rounds, with retries | `ArbitrationTest` |
| The database refuses a second winner even without the room lock | `ArbitrationTest` |
| Two judgements at once score once; a crowded room does not block another; the last seat is sold once | `ArbitrationTest` |
| Early, late, stale, repeated and conflicting commands; corrections; practice; timers with the host away; failed writes; restart | `CompetitionTest` |
| Impersonation, wrong and expired credentials, a host replaced mid-request, other rooms, approval, full, locked, hidden scores in HTTP and WebSocket payloads | `AccessTest` |
| Registration, sign-in, resets, sign-out closing desks, claiming, ownership, templates, setup copies | `AccountTest` |
| Single-use invitations, every permission, removal during a command, hidden scores, two organisers on one answer | `CohostTest` |
| Report totals against the ledger, replay of corrections and removals, downloads, who may read them | `ReportTest`, `CsvTest` |
| One first administrator, password again, suspension freezing timers, settings, audit history | `AdminTest` |
| Connection, request and attempt limits; a hall on one address | `LimitsTest` |
| Reconnecting, resending, silent links, clock difference | `roomConnection.test.ts` |
| A whole event in separate browsers, an offline phone, a killed server, recovery on another device | `e2e/live.spec.ts` |
| No sideways scrolling at 360, 390, 768, 1024, 1366 and 1440 px | `e2e/live.spec.ts` |
| Demonstration: classic, ranked, rebound, reconnection, projector | `e2e/demo.spec.ts` |
| Live Ranked order and exclusive deadline, Rebound team exclusions, team policies, qualification and stage-local reversals | `AdvancedCompetitionTest` |
| 50 simultaneous team members in Classic and Ranked, in addition to the five individual trials | `ArbitrationTest` |
| Flyway upgrades a V1 room with a resolved attempt, score and reversal to V2, V3 and V4, in a separate schema | `CompetitionMigrationTest` |
| Limits shared through Redis, each replica's share while Redis is down, refunds that leave nothing behind | `LimitsTest` |
| Presence from a replica not yet heard from is kept; unconfirmed entries are ignored, then removed; malformed notices are ignored | `PresenceTest` |
| A revoked socket is sent nothing, even by a broadcast already under way | `ClientConnectionTest` |
| Says when its server cannot hear the others; a reconnect to another server shows its full state | `roomConnection.test.ts` |
| Live Ranked, team Rebound and a three-stage competition across independent contexts | `e2e/live.spec.ts` |
| A: template to new event. B: guest event claimed, opened elsewhere. C, G, H: crew, two organisers judging one answer, removal. D, E: team report, downloads, replay. F: suspension | `e2e/events.spec.ts` |
| A copied event keeps team names with commas, apostrophes and emoji, and its whole setup; a draft never stores the passcode, before or after a reload, and an old draft is cleaned (IND-05, IND-08) | `e2e/drafts.spec.ts` |
| Metrics only on the management port; nothing else in Actuator; the outbox age is fresh when scraped alone (P4-001, P4-003) | `ObservabilityTest` |
| Replay rebuilds team membership as of each moment; legacy moments say partial (IND-02). A completed stage keeps its roster; a late joiner cannot qualify; desk, report, download and replay agree (IND-07). The host desk stays flat over 40 questions; every entry is pageable and undoable | `HistoryTest` |
| Reports and downloads at 49,999, 50,000 and 50,001 answers, the last changing accuracy, standings and counts (LL-005) | `ReportScaleTest` |
| A failed socket check after a committed revocation is retried and not reported to the committer (P4-004) | `AccessChangeTest` |
| Queued private states are dropped when a co-host's permissions change; acknowledgements stay | `ClientConnectionTest` |
| Expired outbox leases are sent behind 5,000 held-back notes, which stay untouched | `OutboxClaimTest` |
| A snapshot's counts, read in one statement, equal the separate queries they replaced, including an undo target beyond the desk's 20 lines | `SnapshotLoaderTest` |
| A replica that hears its own heartbeat again stops skipping Redis at once | `BusTest` |
| Alert rules fire, and stay quiet in maintenance | `deploy/monitoring/prometheus/alerts.test.yml` |
| Organiser and console pages from 360 to 1440 px, without console errors | `e2e/events.spec.ts` |

Two organisers judging one answer is played in a fixed order since Phase 5: the scorer's desk is held one step behind with Playwright's WebSocket routing, so both press Correct on the same answer and the second is told it was already scored. Clicking both at once was a race the test itself could lose on a slow engine (P4-005); true simultaneity is proved against the database by `CohostTest` and `ClusterTest`. The browser fixture waits until the server's ports are free before restarting it, and a server that stops says why: its exit status and the end of `test-results/server.log` are in the failure message.

The suite defaults to Chromium. Run `npx playwright install firefox webkit` and set `LIVELIGHT_BROWSER=firefox` or `LIVELIGHT_BROWSER=webkit` for the other engines. Set `LIVELIGHT_TEST_JAR` when testing a separately built jar, for example one copied from the Compose server. The backend helper binds port 18080, and Vite previews bind ports 4173 and 4174. Run one browser suite at a time.

## Across replicas

`ClusterTest` starts three LiveLight servers as separate JVM processes on one PostgreSQL and one Redis, each reached through a TCP proxy the test can cut. Each test chooses which replica every browser talks to, so "a host on A, a player on B" is certain rather than likely. Replica B's clock runs four seconds fast and C's four seconds slow, all the time. Logs are in `server/target/cluster/`.

| Shown | Test |
|---|---|
| A command on A reaches screens on B and C; presence crosses replicas | `whatTheHostDoesOnOneReplicaReachesScreensOnTheOthers` |
| A second tab keeps someone connected; the last tab leaving is seen on another replica | `aSecondTabKeepsSomeoneConnected…` |
| 51 players on three replicas press at once: one winner, the same on every screen | `fiftyOnePlayersOnThreeReplicasPressAtOnceAndOneWins` |
| 18 team members on three replicas: one Ranked place per team, positions 1 to 3 | `teamMembersOnDifferentReplicasTakeOneRankedPlaceEach` |
| A Rebound exclusion holds when the player tries through another replica | `aReboundExclusionHoldsOnEveryReplica` |
| Host and co-host on different replicas judge the same answer at once: one score | `twoOrganisersOnDifferentReplicasJudgeOneAnswerOnce` |
| A command id resent through another replica: one effect; a changed payload: conflict | `aCommandRetriedThroughAnotherReplicaHasNoSecondEffect` |
| Recovery on C closes the old host's desks on A and B | `aRecoveredRoomClosesTheOldHostsDesksOnEveryReplica` |
| A co-host removed on A is cut off on B; one who loses judging mid-answer is refused | `aCoHostRemovedOnOneReplica…` |
| 15 guesses over three replicas at once meet one limit of 10 | `fifteenGuessesSpreadOverThreeReplicasMeetOneLimit` |
| A three-second timer ends after three seconds, once, despite skewed clocks | `aTimerExpiresOnceAndOnTime…` |
| A Ranked window closes on time after the replica that opened it is killed | `aRankedWindowClosesOnTimeAfterTheReplicaThatOpenedItDies` |
| A killed replica's player shows as gone, then carries on through another as the same person | `aKilledReplicasPlayersShowAsGone…` |
| A change whose replica never sends its notes still reaches everyone, sent by another relay | `aChangeCommittedByAReplicaThatDiesAtOnce…` |
| A relay killed after sending and before crossing off: the note goes out twice, the screen shows it once | `aRelayThatDiesAfterSendingIsRepeatedHarmlessly` |
| Without Redis: screens say updates may lag, a change on A reaches B from the database, a removal still closes a desk, the outbox drains afterwards | `withoutRedisEveryReplicaStaysCorrect…` |
| A Redis that hangs instead of refusing: after the first timeout, joins and presses are answered at once | `aHangingRedisSlowsNothingDown` |
| Without PostgreSQL: a press is refused and nothing is decided; play resumes afterwards | `withoutPostgresNothingIsDecided…` |
| Three replicas started together on an empty schema migrate once | `theReplicasStartedTogetherAndMigratedOnce` |

### Three replicas in a browser

`e2e/cluster.spec.ts` plays a three-stage team event (Classic, Ranked, Rebound) with a host, a co-host, a projector and four phones, each in its own browser context, through nginx and three replicas. It reads which replica each screen uses from its live messages and makes sure the co-host is not on the host's replica. Along the way it:

- kills the replica that holds one phone's socket;
- pauses Redis, then unpauses it;
- removes the co-host while their desk is open;
- finishes the event;
- restarts every replica, and checks that the report and the standings download are unchanged.

```bash
SERVER_REPLICAS=3 LIVELIGHT_DIAGNOSTICS=true COMPOSE_PROJECT_NAME=livelight-p4 docker compose up --build --wait
cd web && LIVELIGHT_CLUSTER_URL=http://localhost:8000 LIVELIGHT_CLUSTER_PROJECT=livelight-p4 npx playwright test
```

Use a project name of its own: the test kills and restarts that project's containers.

### Preliminary measurements

Not a benchmark: one machine, short runs, both clients and servers on it. Their only use is to compare one replica with three, and to see that nothing breaks. Phase 5 will measure properly.

**Environment.**
- Machine: Windows 11 with Docker Desktop 29.10 (WSL 2), 12 logical CPUs, 9.6 GB of memory for Docker.
- Containers: PostgreSQL 18, Redis 8, nginx 1.29, Java 21 replicas with default settings and 10 database connections each, `LIVELIGHT_DIAGNOSTICS=true`.
- Client: `bench/measure.mjs`, run with Node 22 on the same machine, through nginx.

**Workloads.**
- **Contested:** one room with 60 players. 15 questions; for each, the host opens, all 60 press at once, the host judges and moves on.
- **Independent:** six rooms with 10 players each, all played at the same time.
- The host waits 0.8 s between questions to stay under 40 commands in 10 seconds.

**Measures.**
- **Ack:** from sending a command to its acknowledgement.
- **Propagation:** from the host's acknowledgement of "open buzzer" to each phone showing that version.
- The database was sampled twice a second.

| Replicas, run | Workload | Ack ms p50 / p95 / p99 | Propagation ms p50 / p95 / p99 | One winner per question | Unexpected errors | Most DB connections | Most notes waiting |
|---|---|---|---|---|---|---|---|
| 1, first | contested | 245 / 468 / 548 | 22 / 34 / 41 | 15 of 15 | 0 | 11 | 4 |
| 1, first | independent | 75 / 188 / 226 | 17 / 37 / 44 | 90 of 90 | 0 | | |
| 1, second | contested | 206 / 384 / 408 | 20 / 28 / 34 | 15 of 15 | 0 | 11 | 2 |
| 1, second | independent | 51 / 139 / 178 | 11 / 27 / 53 | 90 of 90 | 0 | | |
| 3, first | contested | 218 / 409 / 493 | 22 / 30 / 35 | 15 of 15 | 0 | 31 | 2 |
| 3, first | independent | 54 / 163 / 201 | 17 / 39 / 48 | 90 of 90 | 0 | | |
| 3, second, just restarted | contested | 334 / 652 / 974 | 33 / 54 / 60 | 15 of 15 | 0 | 31 | 2 |
| 3, second, just restarted | independent | 76 / 354 / 653 | 25 / 104 / 136 | 90 of 90 | 0 | | |
| 3, after the review fixes | contested | 267 / 544 / 678 | 33 / 51 / 58 | 15 of 15 | 0 | 31 | 2 |
| 3, after the review fixes | independent | 53 / 228 / 485 | 17 / 68 / 111 | 90 of 90 | 0 | | |

The first six runs were measured before the independent review's fixes (presence leases, skipping a hanging Redis), the last two after them.

"Most DB connections" counts every client connection to PostgreSQL, the sampler's own included: each replica's pool opens all its connections at start.

**Recovery.** Three replicas, 30 phones in one room; the replica holding the first phone's socket was killed. Time until each affected phone had a socket on another replica and its first snapshot there:

| Run | Phones affected | p50 | Slowest |
|---|---|---|---|
| 1 | 10 | 0.75 s | 3.3 s |
| 2 | 10 | 0.76 s | 2.7 s |
| 3 | 10 | 2.6 s | 4.6 s |
| 4, after the review fixes | 10 | 0.69 s | 3.2 s |

**What this says.**
- Three replicas made nothing faster here, and nobody should expect them to. Every press for one room still waits for that room's row lock in one database, and all the replicas share one machine's CPUs.
- What three replicas bought is survival: a killed replica's phones were back within five seconds, and nothing committed was lost.
- An acknowledgement for a contested press includes waiting behind the other 59 presses in that room.
- Notes waiting in the outbox stayed under five, so the relay kept up.
- The spread between runs is large: JVM warm-up, Docker Desktop and the client itself all share the machine. Recovery times depend on whether nginx first tries the dead replica's old address, until it looks the name up again five seconds later.
- The CI job `cluster` runs a shorter version (five questions) on GitHub's runner and keeps `measurements.json` as an artifact. Those numbers are from a different machine and are not comparable.

## Phase 5 results

On the final commit of the branch, on one Windows machine with Docker Desktop:

| Suite | Result |
|---|---|
| `./mvnw verify` | 158 tests, all pass (144 in Phase 4), about 5 minutes |
| `npm run typecheck`, `npm test`, both builds | pass; 44 tests |
| Browser suite, Chromium | 18 of 18 pass, including `drafts.spec.ts` and the reordered "C, G and H" |
| Browser suite, Firefox and WebKit | run by CI only; the browsers are not installed on the development machine |
| `promtool check config`, `promtool test rules` | pass, 10 rules |
| Monitoring with three replicas, a replica killed, Redis frozen | as expected; see [results](performance-results.md) |

`ClusterTest` failed in 2 of 3 runs on this branch before the presence fix in `Bus` (a replica kept skipping Redis for a few seconds after it came back); with it, 3 of 3 and the full suite pass. One further run failed when a test replica's port was taken at start; the test support now chooses each replica's ports together. Phase 4's `ClusterTest` passed 3 of 3 with the same presence code: its timing missed the window.

## What this does not show

- The 50-player tests check correctness under contention on one machine. They are not load or scalability benchmarks, and neither are the measurements above.
- Three replicas on one machine show that a crashed process is survived, not that a lost machine is. PostgreSQL, Redis and nginx were never made to fail over, because each is single.
- Not run: a slow socket slowing others on another replica (each socket has its own bounded queue, tested on one replica), network partitions that split replicas from each other but not from PostgreSQL, and anything with more than one machine.
- Playwright uses desktop browser binaries with phone-sized windows. Its WebKit run is distinct from Safari on a physical Apple device.
- Hosted tests with physical phones, projectors, venue networks and assistive technology remain in the [manual acceptance checklist](manual-acceptance-testing.md).
