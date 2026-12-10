# Architecture

One Spring Boot application, run as one or several identical replicas, with one PostgreSQL database, one Redis and one React app. Everything is served from one origin.

```mermaid
flowchart LR
  H[Host desk] & P[Player phone] & D[Big screen] -->|REST + WebSocket| W[nginx or Vite proxy]
  W --> S[Spring Boot]
  S -->|locked transaction per command| DB[(PostgreSQL)]
```

## Server packages (`app.livelight`)

| Package | Owns |
|---|---|
| `room` | Creating, finding and previewing rooms; the room row and its lock; retention |
| `participant` | Joining, names, approval, suspension, readiness |
| `round` | Arming, buzzing, judging, reopening, timers |
| `scoring` | Score entries and standings |
| `session` | Cookies, tokens, permissions, recovery, attempt limits, origin check |
| `account` | Registration, sign-in, administrator setup, templates |
| `crew` | Co-hosts, their invitations, and who counts as an organiser of a room |
| `report` | Reports, replay and downloads. Reads only |
| `admin` | The console: rooms, platform settings, audit history |
| `command` | The one path every live command takes |
| `live` | WebSocket connections, snapshots, role-specific views |
| `shared` | Rejection codes, error responses, settings, audit log, background job claims |
| `cluster` | What several replicas share: the database clock, the outbox and its relay, Redis notices, presence |

Controllers and the WebSocket handler only parse and delegate.

The engine remains a modular monolith. `RoundService` uses a shared attempt lifecycle with small mode-specific branches. `TeamService` owns membership and eligibility policy, `StageService` controls activation and qualification, and `ScoreService` appends ledger entries. PostgreSQL arbitrates serialized commands and constrains recorded outcomes. All three modes use the same session, command acknowledgement and snapshot delivery paths.

```mermaid
sequenceDiagram
  participant Browser
  participant Gateway
  participant PostgreSQL
  participant Publisher
  Browser->>Gateway: Authenticated command with attempt or stage ID
  Gateway->>PostgreSQL: Lock room and check session and deadline
  Gateway->>PostgreSQL: Write state, score, history and acknowledgement together
  PostgreSQL-->>Gateway: Commit
  Gateway-->>Browser: Acknowledge the command
  Publisher->>PostgreSQL: Read a consistent room snapshot
  Publisher-->>Browser: Send the role's projection
```

The timer sweep runs the same expiry rule under the room lock, on every replica; a timer still expires once. A Ranked window persists in the room timer, so closing the host browser or restarting the application leaves the committed queue and deadline available.

## One command, start to finish

```mermaid
sequenceDiagram
  participant C as Client
  participant G as CommandGateway
  participant DB as PostgreSQL
  participant R as RoomPublisher
  C->>G: buzz (command id, attempt id)
  G->>DB: BEGIN, lock the room row
  G->>DB: session still valid?
  G->>DB: seen this command id before?
  G->>DB: apply a timer that has run out
  G->>DB: rules, changes, event, room version + 1
  G->>DB: remember the result, outbox note, COMMIT
  G-->>C: ack (accepted or rejected, room version)
  G->>R: publish to this replica's screens
  R->>DB: read one consistent snapshot, check sessions
  R-->>C: snapshot, cut down for each role
  Note over G,R: other replicas hear through the outbox and Redis
```

The room row lock is the queue: two commands for one room can never interleave, even from two replicas. Commands for different rooms do not wait for each other.

Rule failures roll back to a savepoint, so a rejected command changes nothing but its remembered result.

## Accounts and room sessions

The live code knows only room sessions. An account is one way to get one.

```mermaid
flowchart LR
  A[Account] --> AS[Account session<br/>cookie ll_account, 14 days]
  AS -->|opens an owned room| H[Host session<br/>ll_host_CODE]
  K[Recovery key or<br/>creating as a guest] --> H
  I[Invitation, single use] --> C[Co-host session<br/>ll_crew_CODE]
  N[Name and room code] --> P[Player session<br/>ll_play_CODE]
  H & C & P --> G[CommandGateway<br/>checks session and permission<br/>in the command's transaction]
```

Host sessions that came from an account are linked to its session. Signing out, changing the password or disabling the account deletes them together, and their open connections are closed.

```mermaid
stateDiagram-v2
  direction LR
  [*] --> Guest: created signed out
  [*] --> Owned: created signed in
  Guest --> Owned: claimed once, by a signed-in host
  Guest --> Deleted: retention
  Owned --> Deleted: owner deletes it, or retention
```

## Who may do what

```mermaid
flowchart TD
  R[Request] --> Q{Who is asking?}
  Q -->|Host session| H[Everything in the room]
  Q -->|Co-host session| C[Only the permissions stored for them now]
  Q -->|Player session| P[Buzz, ready, choose a team]
  Q -->|Administrator, password re-entered within the hour| A[Console only. No scores, no rounds]
  Q -->|Nobody| N[Public view]
```

| Permission | Covers |
|---|---|
| `rounds` | Start, pause, open, close, reopen, next question, timers |
| `adjudicate` | Judge answers |
| `award` | Bonus and penalty |
| `correct` | Undo, and corrections |
| `participants` | Approve, suspend, remove, rename, lock entries |
| `teams` | Teams, captains, selected players |
| `display` | Big screen |
| `history` | Score history, report, replay, downloads |
| `settings` | Edit, finish and advance stages |

Only the host may finish the event, manage the crew, replace the recovery key or save the room to an account.

## Inviting and removing a co-host

```mermaid
sequenceDiagram
  participant H as Host
  participant S as Server
  participant C as Co-host
  H->>S: invite (role, permissions)
  S-->>H: link with a 256-bit code after the #
  H->>C: sends the link themselves
  C->>S: accept (code)
  S->>S: clear the code and make a session, in one transaction
  S-->>C: cookie and desk
  H->>S: remove
  S->>S: lock room, mark removed, delete session, commit
  S-->>C: connection closed
  C->>S: anything still on its way
  S-->>C: refused
```

## Two organisers, one answer

```mermaid
sequenceDiagram
  participant A as Host
  participant DB as Room row lock
  participant B as Scorekeeper
  A->>DB: judge answer 7: correct
  B->>DB: judge answer 7: incorrect (waits)
  DB-->>A: accepted, +10, commit
  DB->>B: lock granted, answer 7 already judged
  DB-->>B: rejected, nothing changed
  DB-->>A: snapshot
  DB-->>B: the same snapshot
```

## Reports and replay

```mermaid
flowchart LR
  T[(rounds, buzzes,<br/>score_entries)] -->|one read-only snapshot| R[ReportService]
  R --> V[Report page] & C[CSV, JSON]
  E[(room_events)] -->|one page of lines| L[Timeline]
  E -->|people, up to line N| F[ReplayService]
  T -->|ledger, up to line N| F
  F --> M[One moment]
```

A report always adds up to the ledger, because both are the same rows. Counts of right and wrong answers say what was judged, and an answer whose points were later undone is marked. Names are the current ones. A removed player leaves the overall standings but stays in the stages they finished and in the ledger. Replay shows each correction at the time it was made. At most three reports are built at once, so they cannot take the connections a live room needs.

## Several replicas

LiveLight runs as one or more identical server processes, called replicas. Every replica runs the same code against the same PostgreSQL and the same Redis, and holds only its own WebSocket connections. It is still one modular monolith: nothing was split into services.

```mermaid
flowchart LR
  P[Phones, desks, projector] -->|HTTP and WebSocket| N[nginx<br/>no sticky sessions]
  N --> A[Replica A] & B[Replica B] & C[Replica C]
  A & B & C -->|commands, row locks, outbox| DB[(PostgreSQL<br/>the only truth)]
  A & B & C <-->|notices, presence, limits| R[(Redis<br/>nothing kept)]
```

`docker compose up` starts one replica; `SERVER_REPLICAS=3` starts three ([deployment](deployment.md#one-replica-or-three)). Everything below is the same either way.

| Who owns what | PostgreSQL | Redis | Each replica's memory |
|---|---|---|---|
| Winners, queues, scores, timers, history | Yes | No | No |
| Sessions, permissions, accounts | Yes | No | No |
| "Room R changed" | Outbox, until sent | Pub/Sub, in passing | Last version shown per room |
| Who is connected | No | Yes, with leases | Its own sockets |
| Rate-limit counts | No | Yes, two minutes | Only while Redis is unreachable |

Why each choice was made: [ADR 21](adr/0021-postgresql-decides-redis-tells.md) to [ADR 30](adr/0030-connection-budget.md), and for Phase 5 [ADR 31](adr/0031-bounded-live-snapshots.md) to [ADR 35](adr/0035-no-cache.md).

### How a change reaches every screen

```mermaid
sequenceDiagram
  participant P as Phone on A
  participant A as Replica A
  participant DB as PostgreSQL
  participant R as Redis
  participant B as Replica B
  participant H as Host on B
  P->>A: buzz
  A->>DB: lock room, check, write buzz, version 42, outbox note, COMMIT
  A-->>P: ack (accepted, version 42)
  A->>DB: read snapshot, send A's own screens
  A->>DB: relay claims the note
  A->>R: "room R is at 42"
  A->>DB: relay deletes the note
  R->>B: "room R is at 42"
  B->>B: 42 is newer than 41, which B showed last
  B->>DB: read snapshot, check recipients' sessions
  B-->>H: host's view of version 42
```

Three paths carry a change, and any one of them is enough:

1. **Right after the commit**, the committing replica sends its own screens the new state.
2. **The outbox relay** sends a note to Redis, which every replica hears ([ADR 22](adr/0022-transactional-outbox.md), [ADR 23](adr/0023-redis-pub-sub.md)).
3. **Reconciliation:** every replica compares its rooms' versions with the database in one query, every 5 seconds, or every second while it cannot hear Redis ([ADR 25](adr/0025-reconcile-from-snapshots.md)).

A screen is never sent the same version twice, so notices that arrive twice or late cost a version comparison and nothing more.

### What a snapshot reads (Phase 5)

A snapshot is one REPEATABLE READ transaction, so everything in it is from the same moment. It reads the live state in full and the history in part ([ADR 31](adr/0031-bounded-live-snapshots.md)):

| Part | Read | Grows with |
|---|---|---|
| Room, stage, attempt, Ranked queue | by id | nothing |
| People, teams, co-hosts | by room | the roster |
| Standings | `SUM(delta) GROUP BY stage, contestant` over the ledger | the roster (the database reads the ledger's rows by index) |
| Frozen stage rosters | by room | the roster and stages |
| Organisers' desk: 20 newest ledger entries and log lines, counts, undo target, question outcomes | newest first along `(room_id, seq)` | nothing |
| Players' press counts | one grouped count | the roster |

The desk part is read only when an organiser is connected to that replica, the press counts only when a player is. Older history is paged on request (`GET /rooms/{code}/scores`), and reports, replay and downloads read everything, off the live path.

### Who may see metrics

Actuator runs on a second listener in each replica, port 9090, which no proxy forwards and Compose never publishes ([ADR 32](adr/0032-private-management-port.md)). Prometheus reaches it over a network of its own; see [observability](observability.md).

### A crash between commit and notice

```mermaid
sequenceDiagram
  participant A as Replica A
  participant DB as PostgreSQL
  participant C as Replica C relay
  participant R as Redis
  A->>DB: change + outbox note, COMMIT
  Note over A: dies before sending
  C->>DB: claim notes WHERE available_at <= now, SKIP LOCKED
  C->>R: "room R is at 42"
  C->>DB: delete the note
  Note over C,R: had C died after sending,<br/>the claim would run out after 10 s<br/>and the note go out again: harmless
```

### Reconnecting to another replica

```mermaid
sequenceDiagram
  participant P as Phone
  participant N as nginx
  participant A as Replica A
  participant B as Replica B
  P->>N: socket (through A)
  Note over A: killed
  P->>P: offline, buzzer locked, retry after 0.5 s
  P->>N: new socket with the same cookie
  N->>B: upgrade (A is gone)
  B->>B: session checked in PostgreSQL
  B-->>P: full snapshot: identity, team, eligibility, queue place
  P->>P: buzzer unlocks only now
```

No buzz is ever resent. Another command cut off by the drop is resent once with its original id, and PostgreSQL answers it once.

### Ending access everywhere

```mermaid
sequenceDiagram
  participant H as Host on A
  participant A as Replica A
  participant DB as PostgreSQL
  participant R as Redis
  participant B as Replica B
  participant M as Co-host on B
  H->>A: remove co-host
  A->>DB: lock room, revoke, ACCESS note, COMMIT
  A->>R: ACCESS note via relay
  R->>B: ACCESS for room R
  B->>DB: which of my sockets' sessions are still valid?
  B-->>M: queue emptied, closed 4401
  Note over B,DB: if the note is lost, B's next broadcast<br/>checks sessions first, and every 30 s B<br/>checks all its sockets anyway
```

### Failure matrix

What happens on one machine running Compose. The tests named here are in [testing](testing.md).

| Failure | Keeps working | Degrades | Preserved | Recovery |
|---|---|---|---|---|
| One replica crashes | Every screen on the other replicas, every command | Its screens drop; its players show as gone within about 20 s, once their presence lease runs out | Everything committed | Screens reconnect through nginx, measured in 0.7 to 4.6 s; the outbox notes it wrote are sent by other relays (`ClusterTest`, cluster browser test) |
| Relay dies after sending, before deleting | Everything | Nothing visible | Everything | The note is sent again after 10 s; screens ignore the repeat |
| Redis down, unreachable or hanging | Commands, arbitration, scores, sessions, joining. After the first failed call, each replica skips Redis for five seconds at a time instead of waiting for timeouts | Within 6 to 8 s screens say "updates may lag"; until then changes through other replicas arrive within 5 s, afterwards within about a second; presence shows only each replica's own sockets; limits counted per replica at their share | Everything | Heartbeat heard again, every room re-sent, presence confirmed again, waiting notes sent within a second |
| Redis cut off without its connections closing (a network partition) | As above | As above, possibly until TCP gives the connection up, because nothing is sent on a subscription | Everything | As above, once the connection is replaced. Not tested |
| A notice lost on the way | Everything | That room's screens on one replica may lag up to 5 s | Everything | Reconciliation compares versions, and presence, every 5 s |
| PostgreSQL down | Open sockets and their last state | Every command refused with SERVICE_UNAVAILABLE; nothing decided from memory or Redis | Everything committed before | Pool reconnects; a client unsure of a result resends with the same id |
| nginx down | Nothing from outside | Everything | Everything | Restart it; screens reconnect |
| The machine | Nothing | Everything | Database volume | Restart, or restore a backup on a new machine |

**Not highly available.** Three replicas on one machine survive a crashed process, not a lost machine. PostgreSQL, Redis, nginx and the machine itself are each a single point of failure. Redis restarts without losing anything that matters. PostgreSQL has no standby.

### Consistency and guarantees

- **Decisions are linearizable per room.** Every change to a room takes its row lock, whichever replica handles it, so changes to one room happen in one order.
- **Snapshots are consistent.** Each is read in one REPEATABLE READ transaction, so a version always matches the data sent with it.
- **Screens converge.** Every screen eventually shows the latest committed version: within milliseconds on its own replica, usually within tens of milliseconds elsewhere, and within 5 seconds (1 s once degraded) in the worst case.
- **Delivery to Redis is at least once.** Change and note commit together; a note may be sent more than once. Delivery to screens is neither exactly once nor guaranteed per message; the guarantee is about the state they converge to.
- **Fairness is unchanged:** the first eligible press to win the row lock wins ([fairness](fairness-model.md)). Presses through different replicas take different paths, so neither physical order nor global arrival order is promised.

### Walkthrough: a buzz on replica A seen on replica B

1. Asha's phone is connected through nginx to replica A; the host's desk happens to be on replica B.
2. Asha presses. Her phone sends `buzz` with the attempt id over its socket to A.
3. A queues the command behind any others for that room in its own memory, so a crowded room uses one connection, then opens a transaction.
4. `SELECT … FOR UPDATE` locks the room row. If B were handling a press for the same room, A waits here.
5. A reads the time (the database's, [ADR 28](adr/0028-database-time-and-background-jobs.md)), checks Asha's session in PostgreSQL, looks up whether this command id was already handled, checks the deadline and eligibility, and runs `UPDATE attempts … WHERE status = 'ARMED'`. One row updated means Asha won.
6. Still in the same transaction: the buzz row, the room's version raised to 42, a history event, the remembered result and an outbox note for version 42. Then COMMIT.
7. A acknowledges Asha: accepted, version 42. Right after, A sends its own screens the new state.
8. A's relay claims the note, sends "room R is at 42" to Redis and deletes the note.
9. B hears it. B last showed version 41, so it reads the room in one consistent snapshot, checks that the host's session is still valid, and sends the host's view.
10. Had Redis lost the notice, B's reconciliation would have found version 42 within five seconds anyway.

## Publishing

After the state is read, each connection's view goes into its own outbox, written by its own thread, so a slow phone delays nobody. If its outbox fills up (64 messages), it is disconnected and recovers by reconnecting.

**Limit:** each replica has 10 database connections by default ([ADR 30](adr/0030-connection-budget.md)). Commands for one room queue in memory before taking one, so a burst in one room uses a single connection per replica. Tested with 51 players in one room spread over three replicas, not with 500.

## Hosted

Caddy, nginx, Redis, the server and PostgreSQL on one machine. Diagram and instructions: [deployment.md](deployment.md).

## Later

1. **More than one machine.** Replicas on several machines, PostgreSQL with a standby and Redis with a replica. Nothing in the code assumes one machine.
2. **Measurements.** Systematic load tests, profiling and dashboards (phase 5).
