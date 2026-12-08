# Domain and state machine

## Phase 2 competition rules

The room owns stages and contestants. A contestant represents an individual or a team. A buzz records both the contestant and the person who pressed. The score ledger attributes points to the contestant and retains the contributor and answering opportunity for judged answers. Membership locks at event start. Captains and selected players can change between attempts, subject to the active stage's team policy.

```mermaid
stateDiagram-v2
  [*] --> Armed
  Armed --> Capturing: first Ranked buzz
  Armed --> Answering: Classic or Rebound winner
  Capturing --> Answering: capture deadline
  Answering --> Answering: Ranked incorrect or pass with queue remaining
  Answering --> Resolved: final judgement
  Armed --> Resolved: close or timeout
  Resolved --> Armed: reopen with new attempt UUID
```

Ranked assigns positions in the order transactions take the room lock and accept each buzz. The first buzz starts the capture timer. A command processed at the deadline is too late. Pausing holds the window. Incorrect and passed answers advance the queue. Correct, partial and void resolve it. Rebound excludes contestants who answer incorrectly or pass across all attempts of the same question. A void or unanswered attempt is retryable. Partial and correct complete the question. Existing Classic reopen rules remain available.

Stage settings become fixed at activation. The host can complete only a stage with no unfinished question or running timer. The next stage starts with an explicit, validated list of qualifiers, and its question counter begins at one. Overall scores accumulate across stages. Stage standings add entries for that stage, including compensating reversals of its original entries.

## Organisers

A room has one host role, up to 20 co-hosts and at most one owning account. Ownership is set once and never transferred. All of them send the same commands under the same room lock, so every rule below holds however many people are at desks. History records who did what by name.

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

`paused` and `suspended` are flags on the room, not states. An administrator sets `suspended`. It refuses every command and freezes running timers, which continue from the same point when the room is restored.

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
| `stage` | Current `stages` row, with upcoming and completed stages accessible to the host |
| `round.question` | `rooms.question_number`, copied to the round when armed |
| `round.attempt` | `attempts.number` |
| `round.id` | `attempts.id`. Sent back with every buzz and judgement |
| `round.practice` | `rounds.practice`. Uses the current question number but does not use it up |
| `round.excluded` | Contestants with an incorrect answer in Classic, or an incorrect answer or pass in Rebound |

## Invariants

| # | Rule | Kept by |
|---|---|---|
| 1 | Classic and Rebound have one winner. Ranked accepts one position per contestant | Room lock, constrained position and mode, unique position and contestant per attempt |
| 2 | A buzz belongs to one room and one attempt | Composite foreign keys that include `room_id` |
| 3 | Only eligible players can win | Checked under the room lock, which every status change also takes |
| 4 | A repeated command has no second effect | Primary key of `processed_commands` |
| 5 | One answer is scored at most once | `result IS NULL` in the `UPDATE`, unique `score_entries.buzz_id` |
| 6 | Practice never scores | `RoundService.judge` writes no entry |
| 7 | Corrections are added, never rewritten | No code updates or deletes a score entry; unique `reverses_id` |
| 8 | A late buzz cannot hit a later attempt | Buzz names the attempt UUID |
| 9 | Nobody can act as someone else, or beyond their permissions | Actor comes from the session; each command has one permission, read inside its transaction |
| 10 | Ended or suspended rooms refuse play | First check in `CommandGateway`. Score fixes and screen changes stay allowed after the finish |
| 11 | The database is the truth | Clients only ever render server snapshots |
| 12 | An invitation, reset or setup code works once | Cleared or checked under a lock in the transaction that uses it |
| 13 | A report equals the ledger | Built from `score_entries` in one snapshot; nothing is stored twice |
| 14 | Reuse copies setup only | `RoomSetup` has no field for people, scores or the passcode |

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
