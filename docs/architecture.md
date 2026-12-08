# Architecture

One Spring Boot application, one PostgreSQL database, one React app. Everything is served from one origin.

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
| `shared` | Rejection codes, error responses, settings, audit log |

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

The timer sweep runs the same expiry rule under the room lock. A Ranked window persists in the room timer, so closing the host browser or restarting the application leaves the committed queue and deadline available.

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
  G->>DB: remember the result, COMMIT
  G-->>C: ack (accepted or rejected, room version)
  G->>R: publish
  R->>DB: read one consistent snapshot
  R-->>C: snapshot, cut down for each role
```

The room row lock is the queue: two commands for one room can never interleave, even from two server processes. Commands for different rooms do not wait for each other.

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

## Publishing

After commit the publisher reads a fresh snapshot and puts it in each connection's own outbox. Each connection has its own writer thread, so a slow phone delays nobody. If its outbox fills up, it is disconnected and recovers by reconnecting.

**Limit:** connections and presence are in this process's memory. If the process dies after a commit and before the broadcast, clients get the truth from the snapshot they receive on reconnecting.

**Limit:** there are 10 database connections. Commands for one room queue in memory, in order of arrival, before taking one, so a burst in one room uses a single connection and cannot stall the others. Tested with 50 players in one room, not with 500.

## Hosted

Caddy, nginx, the server and PostgreSQL on one machine. Diagram and instructions: [deployment.md](deployment.md).

## Later

1. **Outbox.** `room_events` is already written in the command's transaction. A relay can read it in `seq` order.
2. **Several instances.** The relay tells every instance "room X is now version N" (Redis pub/sub is enough), and each publishes to its own sockets. Arbitration does not change.
3. **Clock.** Deadlines use the application clock. With several instances, read the time from the database after taking the lock.
