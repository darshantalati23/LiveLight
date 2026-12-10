# Benchmarking

How LiveLight's performance is measured, so that a number in [performance-results.md](performance-results.md) can be reproduced or challenged. Phase 5.

## The harness

`bench/measure.mjs` is one Node 22 script with no dependencies. It speaks LiveLight's own protocol: it creates rooms over REST, joins players, opens their WebSockets, and plays questions exactly as the app does. It replaces the Phase 4 script of the same name and keeps its two original workloads under `WORKLOAD=standard`.

We looked at k6 and did not add it. Every workload here needs protocol state (the current attempt id, which version a phone has seen, who won) and correctness checks after each question, and k6's WebSocket scripting would only duplicate this client. Plain HTTP load is not where LiveLight's risk lies.

### What it measures

| Name | Measured from → to | Where |
|---|---|---|
| **buzz ack** | a phone sending `buzz` → that phone receiving its acknowledgement | client |
| **winning / losing buzz ack** | the same, split by outcome | client |
| **host ack by type** | the host sending `round.arm`, `judge`, `round.next`, … → its acknowledgement | client |
| **propagation** | the host receiving the acknowledgement of `round.arm` → each phone receiving a snapshot of that version or later | client |
| **REST snapshot** | `GET /rooms/{code}/snapshot?role=host` sent → body fully read | client |
| **committed judgements per second** | answers judged and committed, divided by wall time | client |
| **server command time** | `livelight_command_seconds` and its parts | server, Prometheus |
| **statements, rows, execution time** | `pg_stat_statements`, reset before each measured step | database |

Buzz and host samples are never mixed. A losing buzz is an expected refusal and is counted separately from an unexpected error. "Commands per second" includes every losing press, so it is reported beside **committed judgements per second**, which is the number of questions actually decided.

**Timing.** Every time is `performance.timeOrigin + performance.now()`, the same high-resolution clock in every thread of the process. Phones run in `WORKERS` worker threads (default: a third of the logical CPUs, 2 to 4), each with its own event loop, so a burst of 100 snapshots is not timed by when one thread got round to reading it. Each incoming frame is timestamped before it is parsed. What remains in a client figure is the network stack of this machine and the worker's own scheduling; it is not a browser rendering a frame, and not a finger pressing a screen. Those were not measured.

**Percentiles** are nearest-rank over the raw samples of a run (`p95` of 100 samples is the 95th smallest). `RAW=dir` writes every sample to `dir/samples.csv` so they can be recomputed.

### Correctness checks

A run is only reported as a result if every check passed; otherwise the script exits with status 1 and lists what failed.

- **Classic:** exactly one accepted press per question.
- **Ranked:** the host's queue holds exactly the accepted presses, with positions 1, 2, … and one contestant each.
- **Rebound:** after the first answer is judged incorrect and the question reopens, that player's press is refused and exactly one other is accepted.
- **Scores:** at the end, every contestant's total on the server equals what the harness judged (+10 correct, −5 incorrect).
- Any refusal that is not an expected one (losing the race, a closed buzzer, an excluded player) counts as an unexpected error.

### Workloads

| `WORKLOAD=` | What | Settings |
|---|---|---|
| `standard` | Phase 4's: one room of 60 players and six rooms of 10, at once | `QUESTIONS` (15) |
| `contention` | one room per size; every player presses every question | `PLAYERS` (2,10,25,50,100), `QUESTIONS` (10), `MODE` (classic, ranked, rebound) |
| `independent` | several rooms playing at the same time | `ROOMS` (6), `PLAYERS` (10), `QUESTIONS` |
| `payload` | one player; sizes and REST snapshot times after 0, 10, 40, 100 and 200 questions | `ROUNDS` |
| `sustained` | rooms playing continuously, reported per minute | `ROOMS` (4), `PLAYERS` (25), `DURATION` seconds (300) |
| `idle` | many spectator sockets (250 a room) while each room plays | `SOCKETS` (500), `HOLD` seconds (120) |
| `reports` | the same contested room twice: alone, then while its organiser reads reports and downloads | `PLAYERS` (50), `QUESTIONS` (10) |
| `recovery` | kills the replica holding the first phone and times each affected phone to a fresh snapshot elsewhere | `PLAYERS` (60); 3 replicas and `LIVELIGHT_DIAGNOSTICS=true` |

Every workload respects the server's limits instead of switching them off: a host sends at most 36 commands in 10 seconds (the server allows 40), rooms are created at most 25 a minute (30 allowed), and a room holds at most 250 spectators (300 allowed across replicas).

## Running it

Start an isolated stack with the benchmark overrides: `pg_stat_statements`, and fixed resources per container so runs are comparable.

```powershell
$env:COMPOSE_PROJECT_NAME = "ll5-bench"; docker compose -f compose.yaml -f bench/compose.bench.yaml up --build --wait
```

```powershell
$env:WORKLOAD = "contention"; $env:MODE = "classic"; node bench/measure.mjs http://localhost:8000 > contention.json
```

Three replicas: set `$env:SERVER_REPLICAS = 3` and `$env:LIVELIGHT_DIAGNOSTICS = "true"` before `up`. On Linux the same variables go in front of the command. Remove the stack and its data afterwards with `docker compose -f compose.yaml -f bench/compose.bench.yaml down -v`; only use `-v` on a project made for benchmarks, since it deletes that project's database.

To compare with Phase 4, build `5c5d5c3` from a separate git worktree under another project name, and run the same commands against it. The harness works unchanged against both.

## Rules we kept

- **Same machine, same settings, one stack at a time.** Phase 4 and Phase 5 were measured on the same machine, the same Docker limits, the same workloads, alternately, with nothing else running. Numbers from the independent audit's machine are quoted only as references, never as comparisons.
- **Warm-up.** Each stack plays one discarded `contention` run (10 players, 10 questions) after starting, so the JIT has compiled the hot path.
- **Repetitions.** Every comparison is at least two runs per configuration, in alternating order (P4, P5, P4, P5). Both runs are reported, not the better one.
- **Per-replica resources.** `bench/compose.bench.yaml` gives each replica 2 CPUs and 1 GB, PostgreSQL 2 CPUs and 1 GB. Three replicas therefore have three times the CPU of one: a *fixed per-replica* comparison, not a fixed total. On one machine both share the same cores, so three replicas cannot be expected to be faster for one room.
- **The client is on the same machine.** It competes for CPU with the servers. Its own CPU use is reported by the run's `workers` and environment notes.
- **Negative results are kept.** A change that did not help is reported as such, with its numbers.
