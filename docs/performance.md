# Performance design

Why LiveLight's hot path looks the way it does after Phase 5, and what was tried. The numbers behind every claim are in [performance-results.md](performance-results.md); how they were measured is in [benchmarking.md](benchmarking.md).

## What must stay true

Nothing here was bought by weakening correctness:

- PostgreSQL decides every outcome. A command locks its room's row, checks the session, the attempt, the deadline and eligibility, writes the change, its history line, its outbox note and its remembered result, and commits, all in one transaction. That did not change.
- Redis only tells replicas that a room moved on. It decides nothing, and losing it loses nothing.
- The score ledger and the event history are append-only and complete. No row is summarised away or deleted to make a read cheaper.

## Live state and history are read separately

```mermaid
flowchart LR
  subgraph hot[Every change, every connected screen]
    R[room, stage, attempt, queue] --> S[Snapshot]
    P[people, teams, rosters] --> S
    T["totals: SUM(delta) GROUP BY stage, contestant"] --> S
    D["desk: newest 20 ledger and log lines, counts"] --> S
  end
  subgraph cold[On request, paged]
    L["GET /scores?before=seq"] --> H[host's full ledger]
    TL["GET /timeline?from="] --> H2[replay]
    X[report and downloads] --> H3[every row, streamed]
  end
```

**Before.** `SnapshotLoader` read the room's whole ledger and whole event history for every change, and the host's desk carried both. With one player and nothing else changing, the host's message grew by about 2 KB per question for the rest of the event (the audit measured 82,430 bytes after 40 questions). It was not one large message: it was every message the host received, read again from the database every time.

**After.** A snapshot holds the live state in full and the history in part, and reads its counts in one statement (`HistorySummary`):

- **Totals** come from one grouped query over the ledger, one row per contestant and stage. Standings, stage tables, reports and replay all rank those totals with the same function (`Standings.rankTotals`).
- **The desk** carries the 20 newest ledger entries and log lines, how many entries there are, the entry "Undo last" would take back (however old), and how each question of the active stage ended. Those replace everything the console used to work out from the full history.
- **Only what is needed** is read: no desk data when no organiser is connected to that replica, no press counts when no player is.
- **Older history** is one request away. The score history pages with `seq` as a cursor, newest first, so a new entry never shifts a page; any entry can still be inspected and undone. Replay and downloads read everything, on request, never on the live path.

The trade-off: the desk shows recent history only, and the console has to fetch older entries. In return a host's message is bounded by the roster and the number of stages, not by the length of the event.

## Standings from SQL

We considered a maintained totals table, updated in the same transaction as each ledger insert. We did not build one:

- The grouped query reads the room's ledger rows through `score_entries (room_id, seq)`, but returns one row per contestant and stage. Its cost grows with the ledger only on the database side, where rows are small and in cache: a whole host snapshot, every statement included, took 2.3–2.5 ms of database time at 200 questions ([results](performance-results.md)).
- A second copy of the scores is a second thing to keep consistent through undo, corrections, stage ownership and migrations. The ledger would stop being the only source of truth.

If an event ever had tens of thousands of score entries on its live path, the next step would be exactly that table, checked against the ledger by a test. Nothing measured asks for it yet.

## Reports count everything

Phase 4 read at most 50,000 answers into memory to build a report, so larger events had wrong totals (LL-005). Now:

- every total, accuracy figure and tally is counted by PostgreSQL over every row, grouped by person, contestant, stage and result: a result the size of the roster;
- the report page shows the first 5,000 lines and says so;
- downloads are written while they are read, from a server-side cursor (fetch size 1,000) in one REPEATABLE READ transaction: complete, consistent with each other, and in flat memory.

At most three reports or downloads run at once, so they cannot take the connections a live event needs.

## The outbox claim

The relay claims due notes with `FOR UPDATE SKIP LOCKED`. Its cutoff was `available_at <= clock_timestamp()`. `clock_timestamp()` changes while a statement runs, so PostgreSQL cannot use it to bound an index scan: it walked the primary key and filtered every row. After a long Redis outage, when thousands of notes are held back, every claim read all of them. With `statement_timestamp()`, fixed for the statement, the claim walks `outbox (available_at, id)` and reads only the due notes. A note that becomes due during the statement is claimed by the next one, at most half a second later. Leases still start at `clock_timestamp()`, and nothing else changed: short claim transactions, expiring leases, sending outside any transaction, duplicates tolerated.

This substitution was **not** applied anywhere else. Deadlines in arbitration are read from the database clock in Java after the room lock is taken (`DatabaseClock`), and must be the time of that moment.

## Connection budget

Each replica's pool has 10 connections (`LIVELIGHT_DB_POOL`); three replicas and the tools use about 31 of PostgreSQL's 100 (ADR 30). Phase 5 did not change the pool. In the measurements the room lock wait stayed under 2 ms at p95 in a single contested room; with six rooms at once it reached 7–10 ms at p95, while the 2-CPU server itself was saturated ([results](performance-results.md#several-rooms-at-once-a-regression-narrowed)). Raising the pool would let more commands wait on the same room lock, not make any faster. The per-room queue (`CommandGateway`) still keeps one crowded room from taking every connection.

## One room serialises; many rooms scale

A heavily contested room is serialised by its row lock: 100 presses for one question are decided one after the other, each in its own short transaction. That is what makes "one winner" a database fact rather than a hope. Its cost shows as the tail of the buzz acknowledgement in a 100-player room: the last press waits for the 99 before it. Phase 5 made each of those transactions cheaper (a losing press reads the room, finds the attempt taken, records its result and commits), but did not remove the queue, and could not without giving up the guarantee.

Independent rooms do not wait for each other: different rows, different locks, and replicas spread the sockets. That is where more replicas help, on more machines. Three replicas on one machine share its CPUs and its one database, so they buy surviving a crashed process, not speed.

## Caching

The brief invited Redis cache-aside caching where measurements justified it. We measured the candidates and added none:

| Candidate | What we measured | Decision |
|---|---|---|
| Snapshot reads (per change, per replica) | After the snapshot change, one read is a few small indexed queries; its server time is in the results | Not worth a cache: a Redis round trip and deserialisation would cost about as much, and a cached snapshot would need invalidation on every change, which is every read |
| Completed-event report | Report time for a finished event, against how often reports are requested | Requested a few times per event; an organiser's report is rate-limited to 30 a minute |
| Room and stage configuration | Read with the room row it belongs to | Already free |

There is also a cost particular to this deployment. Redis runs with `maxmemory 128mb` and `volatile-lru`: under memory pressure it evicts keys that have a time to live, which includes presence leases and shared rate-limit counters. Cache entries in the same Redis would compete with that coordination data. A cache would need its own Redis or a different eviction policy, more infrastructure for no measured gain. If a future measurement shows report reads matter (a hosted service where many organisers revisit large finished events), the place to start is a cache keyed by room id and room version, filled after the authorisation check, never holding permissions, with a short TTL in a Redis of its own.

## Backpressure

Every socket has a send queue of 64 messages and a writer of its own. A phone that cannot keep up is closed with 4408 and reconnects to a fresh full state; it cannot slow other phones or the room. `livelight_websocket_queue_depth` and `_queue_max` show it happening. A broadcast builds each distinct view once (every public screen shares one message) and skips a screen that already shows that version.

## Optimisation records

Each change, with what it was meant to do and what happened. Figures in [performance-results.md](performance-results.md).

| | Hypothesis | Change | Outcome |
|---|---|---|---|
| Bounded snapshots | The host's message and its database read grow with every question; bounding history makes them flat | Totals by SQL, 20 recent lines, paged history | −79% at 40 questions, −95% at 200; throughput kept over 15 minutes where Phase 4 halved. Costs 7 more statements per snapshot: slower with several short events at once (regression, see results) |
| Outbox claim | A volatile cutoff prevents the availability index | `statement_timestamp()` | Claim behind 30,000 held-back notes 7.4 ms → 0.6 ms |
| Report aggregation | Counting in Java capped correctness, not only speed | Grouped SQL, streamed detail | Correct beyond 50,000; report and download times in results |
| `undo` lookup | Reading the ledger to undo one entry is O(entries) | Two indexed lookups | Constant; not separately measurable at event sizes |
| Caching | Candidates above | None added | Negative result, above |
| Fewer statements per snapshot | The extra round trips caused the regression with several short rooms | One statement for the counts, undo target from lines already read, log and latest event together, rosters only when needed | 21 → 15.9 statements; 15-minute propagation 26 → 54 ms instead of 40 → 103; six rooms on one replica 43 ms p50 against Phase 4's 27 (was 54–77) |
| Running counters | Would remove the last whole-room counts | Not done: extra writes on every buzz, and the profile shows no hotspot left | Next step only if a measurement asks for it |
| Virtual threads | Already on; no profile showed thread contention | No change | — |
