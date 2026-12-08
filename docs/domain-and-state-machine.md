# Domain and state machine

## Two lifecycles

The room and the buzzer are separate state machines.

```mermaid
stateDiagram-v2
  direction LR
  [*] --> LOBBY
  LOBBY --> LIVE: event.start
  LIVE --> FINISHED: event.finish
  FINISHED --> [*]
```

`paused` and `suspended` are flags on the room, not states. `suspended` has no screen yet; an operator can set it in the database.

```mermaid
stateDiagram-v2
  direction LR
  [*] --> ARMED: round.arm / round.reopen
  ARMED --> BUZZED: first accepted buzz
  ARMED --> RESOLVED: round.close or time out
  BUZZED --> RESOLVED: judge
```

That second one is an **attempt**: one opening of the buzzer. A **round** is one question being played and has one or more attempts. Both have server-made UUIDs. Question numbers are only labels.

## Mapping to the frontend

| Frontend `phase` | Server state |
|---|---|
| `lobby` | Room `LOBBY`, no current attempt |
| `ready` | Room `LIVE`, no current attempt |
| `armed` / `answering` / `resolved` | Current attempt `ARMED` / `BUZZED` / `RESOLVED` |
| `finished` | Room `FINISHED` |

| Frontend | Server |
|---|---|
| `stage` | `stages` row. Live rooms have exactly one |
| `round.question` | `rooms.question_number`, copied to the round when armed |
| `round.attempt` | `attempts.number` |
| `round.id` | `attempts.id`. Sent back with every buzz and judgement |
| `round.practice` | `rounds.practice`. Uses the current question number but does not use it up |
| `round.excluded` | Players with an `INCORRECT` buzz in this round |

## Invariants

| # | Rule | Kept by |
|---|---|---|
| 1 | An attempt has at most one accepted buzz | Room lock, conditional `UPDATE`, `UNIQUE (attempt_id)` on `buzzes` |
| 2 | A buzz belongs to one room and one attempt | Composite foreign keys that include `room_id` |
| 3 | Only eligible players can win | Checked under the room lock, which every status change also takes |
| 4 | A repeated command has no second effect | Primary key of `processed_commands` |
| 5 | One answer is scored at most once | `result IS NULL` in the `UPDATE`, unique `score_entries.buzz_id` |
| 6 | Practice never scores | `RoundService.judge` writes no entry |
| 7 | Corrections are added, never rewritten | No code updates or deletes a score entry; unique `reverses_id` |
| 8 | A late buzz cannot hit a later attempt | Buzz names the attempt UUID |
| 9 | Players cannot act as the host or each other | Actor comes from the session; commands are listed per role |
| 10 | Ended or suspended rooms refuse play | First check in `CommandGateway`. Score fixes and screen changes stay allowed after the finish |
| 11 | The database is the truth | Clients only ever render server snapshots |

## Differences from the TypeScript engine

The browser engine stays as the demonstration's rules. The server deliberately differs:

| Topic | Browser engine | Server |
|---|---|---|
| Undo | Reverses "the last entry" | Names the entry, so two quick presses cannot undo two scores |
| Pause | Blocks some round commands | Blocks every round, judging and timer command |
| Starting during a practice round | Discards it silently | Refused until practice ends |
| Removed player | Can be set active again | Final |
| Finishing mid-answer | Leaves the buzz open | Voids it |
| Deadline passed, expiry not yet run | Buzz accepted | Buzz refused |
| Custom points | Any sign | Sign must match the judgement |
