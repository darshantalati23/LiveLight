# Performance results, Phase 5

What we measured, on one machine, and what it shows, good and bad. Method: [benchmarking.md](benchmarking.md). Design: [performance.md](performance.md). Every table below was computed by `bench/results/phase5/analyze.py` from the run files in [bench/results/phase5](../bench/results/phase5); the complete tables are in [tables.md](../bench/results/phase5/tables.md). Raw per-sample files (14 MB) were not committed; `RAW=dir` reproduces them.

## Setup

| | |
|---|---|
| Machine | Intel Core i5-12450HX (12 logical CPUs), 19.7 GB RAM, Windows 11, Docker Desktop 29.10.1 (WSL 2, 12 CPUs and 9.6 GB for Docker) |
| Client | `bench/measure.mjs`, Node 22.16, 4 worker threads, on the same machine |
| Limits | each server replica 2 CPUs and 1 GB, PostgreSQL 2 CPUs and 1 GB, Redis 0.5 CPU (`bench/compose.bench.yaml`) |
| Versions | Phase 3 `9b096fa`, Phase 4 `5c5d5c3`, Phase 5 at `0b0874d` for the main campaign; the follow-up at `2fadae7` (fewer statements per snapshot) is measured separately below |
| Order | P4, P5, P3, P5, P4 at one replica; then P4 and P5 at three; then 15 minutes of each sustained. Each stack fresh, with a discarded warm-up |
| Correctness | every run passed every check: one winner per Classic question, consecutive Ranked positions, Rebound exclusions, final scores equal to accepted judgements, no unexpected error |

Phase 3 has no Redis and runs one replica only. Numbers from the independent audit's machine are not compared with these.

## The host's message no longer grows with the event

One player, one spectator, nothing else happening. After N questions, the host's live message and a REST snapshot of the host view (10 each, `pg_stat_statements` reset in between):

| Questions | Host message, P4 | Host message, P5 | Change | Rows read per snapshot, P4 → P5 | DB time per snapshot, P4 → P5 |
|---|---|---|---|---|---|
| 0 | 2,949 | 2,709 | −8% | 8 → 12 | 0.6–0.7 → 0.8 ms |
| 10 | 22,708 | 12,121 | −47% | 58 → 50 | 0.7–0.9 → 1.2–1.5 ms |
| 40 | 82,249 | 17,311 | **−79%** | 208 → 90 | 1.3–1.5 → 1.5 ms |
| 100 | 201,482 | 18,292 | −91% | 508 → 150 | 1.9–2.8 → 1.8–2.2 ms |
| 200 | 400,882 | 20,033 | **−95%** | 1,008 → 251 | 3.4–3.5 → 2.3–2.5 ms |

Bytes are identical in both repetitions. The Phase 4 figure at 40 questions reproduces the audit's 82,430 within 0.2%. Phase 3 is the same as Phase 4 (82,206). The brief's target, at least 70% smaller at 40 questions, is met.

Honest limits:
- Phase 5 still grows, slowly: about 17 bytes per question after the first 40, because the active stage's question outcomes are one entry per question. In the 15-minute run below, where a room played over 1,000 questions, the host's message reached 47 KB.
- A snapshot ran 21 statements instead of 14 (separate small reads replaced two large ones), costing slightly more database time with a short history. The follow-up below brought it to 15.9, with less database time than Phase 4 at every size above 10 questions.
- REST snapshot times did not change measurably (16–19 ms p50 at every size, against 13–25 ms): at these sizes the time is dominated by the HTTP path and serialisation, not by the database.

## Long events: 15 minutes of continuous play

Four rooms of 25 players, one replica, every question pressed by everyone, hosts paced under the command limit. Per minute (full table in tables.md):

| Minute | P4 buzz ack p50 / p95 | P5 buzz ack p50 / p95 | P4 propagation p50 | P5 propagation p50 | P4 judgements/s | P5 judgements/s | P4 host message | P5 host message |
|---|---|---|---|---|---|---|---|---|
| 1 | 220 / 454 | 208 / 421 | 36 | 40 | 4.7 | 4.8 | 164 KB | 30 KB |
| 5 | 234 / 454 | 137 / 240 | 75 | 31 | 4.8 | 4.8 | 735 KB | 35 KB |
| 10 | 288 / 585 | 172 / 377 | 100 | 48 | 4.5 | 4.7 | 1.40 MB | 41 KB |
| 15 | 588 / 1,135 | 249 / 554 | 239 | 103 | 2.3 | 4.7 | 1.88 MB | 47 KB |
| Whole run | 3,725 questions, 4.1/s | 4,298 questions, **4.8/s** | | | | | | |

Phase 4 slows steadily and halves its throughput by minute 14, because every change sends and reads an ever larger history. Phase 5 keeps its throughput. It too gets slower over the run (propagation p50 40 → 103 ms): its desk still counts the whole ledger and every press on each change, which grows with the event. Server CPU over the run: P4 166%, P5 92% (mean).

## Contested rooms: no change, by design

One room, everyone presses every question, one replica. Buzz acknowledgement p50 / p95 in ms, both repetitions:

| Players | Phase 3 | Phase 4 | Phase 5 |
|---|---|---|---|
| 2 | 23 / 28 | 26–29 / 47–49 | 27 / 41–45 |
| 10 | 56 / 96 | 71–73 / 126–146 | 57–64 / 109–110 |
| 25 | 100 / 170 | 108–124 / 191–227 | 101–109 / 178–198 |
| 50 | 166 / 290 | 180–202 / 323–359 | 190–193 / 330–343 |
| 100 | 329 / 584 | 361–394 / 614–684 | 368–380 / 652–666 |

The same in Ranked and Rebound (tables.md). Phase 5 is within run-to-run noise of Phase 4. That is expected: in one room every press waits for the room's row lock, so the last of 100 presses waits for the 99 before it. Server side (Phase 5, Classic, 100 players): the room lock wait itself is under 2 ms at p95 and a command's transaction 18 ms; the rest of a losing press's time is queueing behind other presses for that room. The winner is acknowledged in 22–64 ms p95 at every size. Making this faster would mean deciding presses outside the room lock, which is the guarantee itself ([fairness](fairness-model.md)). Phase 3 is slightly faster at small sizes: it has no outbox write or Redis in the transaction path.

## Several rooms at once: a regression, narrowed

*The first measurement below found it; the follow-up after it is the current state.*

Six rooms of ten playing at the same time, one replica:

| | Buzz ack p50 / p95 | Propagation p50 / p95 | Judgements/s |
|---|---|---|---|
| Phase 3 | 83 / 146 | 13 / 35 | 7.9 |
| Phase 4 | 111–125 / 294–351 | 20–22 / 62 | 7.0–7.5 |
| Phase 5 | 153–190 / 349–371 | **54–74** / 114–118 | 7.0–7.2 |
| Phase 4, 3 replicas | 239 / 564 | 57 / 145 | 6.4 |
| Phase 5, 3 replicas | 341 / 729 | 103 / 215 | 5.3 |

Phase 5 was slower here. These events are short (15 questions), so the smaller messages do not help yet, while every snapshot ran 21 statements instead of 14. Throughput was unchanged.

**Follow-up: one statement for a snapshot's counts** (`HistorySummary`, commit "perf(live): read a snapshot's counts in one statement"). The ledger size, judged questions, question outcomes and press counts come from one statement, the undo target from the lines already read, the log and the latest event together, and rosters only once a stage has completed. Measured again on the same machine ([phase5-follow-up](../bench/results/phase5-followup)):

| | Before | After | Phase 4 |
|---|---|---|---|
| Statements per host snapshot | 21 | 15.9 | 14 |
| Rows read per snapshot at 200 questions | 251 | 48 | 1,008 |
| Database time per snapshot at 200 questions | 2.3–2.5 ms | 1.4 ms | 3.4–3.7 ms |
| Six rooms, one replica, propagation p50 (median of 10 runs, alternating blocks) | 54–77 ms (4 single runs) | **43 ms** | 27 ms |
| Six rooms, one replica, buzz ack p50 (median of 10) | 153–191 ms | 142 ms | 118 ms |
| Six rooms, three replicas, propagation p50 | 103 ms | 73 ms | 57–64 ms |
| 15 minutes, propagation p50, minute 1 → 15 | 40 → 103 ms | **26 → 54 ms** | 36 → 239 ms |
| 15 minutes, judgements per second | 4.8 | 4.8 | 4.1 (2.3 at the end) |

The gap with several short rooms on one replica is smaller but still there: about 16 ms at the median, within run-to-run spread of 21–80 ms in both versions. In this workload the 2-CPU server is saturated in both versions, and a CPU profile (Java Flight Recorder) of Phase 5 showed no single hotspot left: the remaining cost is spread over the extra work each change does (metrics, a few more reads). We stopped here. Running counters kept in the command's own transaction would remove the last whole-room counts, at the price of extra writes on every buzz, the hot path; nothing measured asks for that yet.

Three replicas on one machine are slower than one in both versions: they share the same CPUs and the same database, and add Redis and cross-replica notices. On one machine they buy surviving a crashed process, not speed ([performance.md](performance.md#one-room-serialises-many-rooms-scale)).

## Reports during play

A 50-player room played alone, then again while its organiser read the report and downloaded `answers.csv` every 2 seconds:

| | Buzz ack p95 alone → with reports | Report or download p50 / p95 |
|---|---|---|
| Phase 4 | 301–305 → 294–337 ms | 22–23 / 110–182 ms |
| Phase 5 | 291–305 → 291–339 ms | 32–35 / 120–124 ms |

Reports do not disturb play in either version. Phase 5's reports are a few milliseconds slower on such a small event (grouped queries instead of reading rows) and, unlike Phase 4's, correct beyond 50,000 answers (`ReportScaleTest`).

## Many open connections

Spectator sockets while each room plays (one replica: 500 sockets in 2 rooms; three replicas: 1,000 in 4):

| | Propagation to spectators p50 / p95 | Buzz ack p95 |
|---|---|---|
| Phase 4, 1 replica, 500 | 28–30 / 76–83 ms | 27–63 ms |
| Phase 5, 1 replica, 500 | 33–34 / 77–78 ms | 28–52 ms |
| Phase 4, 3 replicas, 1,000 | 40 / 304 ms | 259 ms |
| Phase 5, 3 replicas, 1,000 | 30 / 191 ms | 101 ms |

Server memory peaked at 355–598 MiB per replica in every run (1 GB limit), PostgreSQL at 107–198 MiB. No connection was dropped as too slow.

## Replica loss

Three replicas, 60 phones in one room, the replica holding the first phone killed without warning; each phone on it reconnects every half second through nginx until it has a fresh snapshot from another replica:

| | Phones on the killed replica | Back | To a fresh snapshot p50 / p95 / max |
|---|---|---|---|
| Phase 4 | 20 | 20 | 995 / 2,884 / 2,901 ms |
| Phase 5 | 20 | 20 | 813 / 3,332 / 3,335 ms |

The tail is nginx trying the dead replica before marking it failed. In the monitoring rehearsal the replacement replica was scraped by Prometheus within 12 seconds and `LiveLightReplicaMissing` fired 55 seconds after the kill.

## Redis frozen

Redis paused (connections hang rather than fail) while a Ranked room of 10 played six questions, three replicas: every check passed, scores exact. States reached phones by the database fallback (propagation p95 942 ms instead of about 60). `LiveLightRedisDegraded` and `LiveLightOutboxBehind` fired; 21 notes waited, the oldest 30 seconds. After unpausing, the outbox was empty within 6 seconds and every alert cleared within 9.

## Redis frozen and a replica killed together

Redis paused and one of three replicas killed at the same moment; ten seconds later a Ranked room of 25 played ten questions on the two survivors. Every check passed, with no unexpected error; propagation p50 53 ms, p95 571 ms (the survivors read the database for each other's changes). 217 notes waited in the outbox, the oldest 12 seconds; it was empty 3 seconds after Redis returned. Run on the final code of this branch.

## Hosted rehearsal

The hosted setup (Caddy with its own local certificate, three replicas, loopback only) on this machine, from a clean checkout of this branch:
- `deploy/check.sh` passed all 13 checks, including "metrics are not published" and "the management port is closed".
- Backup, delete, restore: every one of the 24 tables had the same row count and content hash after the restore as before the backup; the checks passed again afterwards.
- Two of three replicas killed: 19 of 20 health checks through Caddy and nginx still answered (one reached a dead replica before nginx skipped it). The replacement replicas answered 30 of 30 API calls. Docker happened to give them the same addresses as before, so this shows recovery, not nginx finding a changed address; Prometheus finding a replaced replica is shown above.

## Outbox claim

The relay's claim, on PostgreSQL 18 with 30,000 notes held back after failed sends and 32 due (the full plans: [outbox-explain.txt](../bench/results/phase5/outbox-explain.txt)):

| | Plan | Rows removed by filter | Execution |
|---|---|---|---|
| Phase 4 (`clock_timestamp()` cutoff) | scans `outbox_pkey` | 30,000 | 7.4 ms |
| Phase 5 (`statement_timestamp()` cutoff) | `outbox_available` index | 0 | 0.6 ms |
| Selection alone, 200 warm repetitions | | | 5.39 → 0.043 ms per claim |
| No backlog, 3 due (the usual case) | either | 0 | 0.5 ms |

## Caching

No cache was added ([ADR 35](adr/0035-no-cache.md)). The measurements behind that:
- A snapshot read takes 8–12 ms p50 server-side in a single room, most of it connection and transaction overhead, and it changes on every write it would serve.
- Reports took 22–35 ms p50 and are requested a few times per event.
- Neither is where any workload above lost time: contested rooms lose it to the room lock, several rooms to the number of statements per snapshot.

## What this does not show

- Real phones, real Wi-Fi, a real hall. The client was on the same machine as the servers.
- More than one machine. Three replicas here shared one CPU and one database.
- Rooms of 500. The largest measured was 100 pressing at once and 1,000 open sockets.
- The hosting hardware. Phase 6 will measure on it.
