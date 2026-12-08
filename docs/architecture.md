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
| `session` | Cookies, tokens, recovery, attempt limits, origin check |
| `command` | The one path every live command takes |
| `live` | WebSocket connections, snapshots, role-specific views |
| `shared` | Rejection codes and error responses |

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

## Publishing

After commit the publisher reads a fresh snapshot and puts it in each connection's own outbox. Each connection has its own writer thread, so a slow phone delays nobody. If its outbox fills up, it is disconnected and recovers by reconnecting.

**Limit:** connections and presence are in this process's memory. If the process dies after a commit and before the broadcast, clients get the truth from the snapshot they receive on reconnecting.

**Limit:** there are 10 database connections. Commands for one room queue in memory, in order of arrival, before taking one, so a burst in one room uses a single connection and cannot stall the others. Tested with 50 players in one room, not with 500.

## Later

1. **Outbox.** `room_events` is already written in the command's transaction. A relay can read it in `seq` order.
2. **Several instances.** The relay tells every instance "room X is now version N" (Redis pub/sub is enough), and each publishes to its own sockets. Arbitration does not change.
3. **Clock.** Deadlines use the application clock. With several instances, read the time from the database after taking the lock.
