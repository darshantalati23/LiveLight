# 4. Arbitration in the database

Phase 1 decision. [ADR 0011](0011-competition-invariants.md) extends the database constraints to Ranked and Rebound while retaining the room lock.

**Context.** Many phones press at once and exactly one must win.

**Options.** Java `synchronized` (breaks with two processes and forgets on restart); a Redis lock (a second source of truth, and locks can expire mid-work); PostgreSQL.

**Decision.** Three layers. Each command locks the room row. The winner is chosen by `UPDATE attempts SET status = 'BUZZED' WHERE id = ? AND status = 'ARMED'`. `UNIQUE (attempt_id)` on `buzzes` is the backstop.

**Consequences.** Easy to reason about: one room, one queue. Presses in one room are handled one after another, so the last of 50 waits for 49 short transactions. Lock order is not guaranteed to be arrival order; see the [fairness model](../fairness-model.md).

**Reconsider when** one room has thousands of players.
