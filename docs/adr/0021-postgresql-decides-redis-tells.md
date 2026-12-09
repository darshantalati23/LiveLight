# 21. PostgreSQL decides, Redis only tells

**Context.** Several identical server replicas now share the work. Each holds its own WebSocket connections, so the replicas must hear about each other's changes. Redis is now available, and so is the temptation to let it decide things.

**Options.** Make Redis the authority for buzzes, using SET NX for "first press wins" or a Redis lock in place of the room row lock. Keep PostgreSQL as the only authority and use Redis only to pass messages.

**Decision.** PostgreSQL decides everything that matters: winners, queue order, scores, timers, sessions and permissions. Redis carries notices ("room R is now at version V"), presence and shared rate-limit counts. Nothing is written to both as truth.

**Consequences.**
- A buzz is still one transaction under the room lock, whichever replica takes it. Classic has one winner, Ranked has unique positions, Rebound keeps its exclusions and the ledger stays append-only. The rules are as in [ADR 4](0004-arbitration-in-the-database.md) and [ADR 11](0011-competition-invariants.md).
- SET NX could say who pressed first, but the winner must also be eligible, the attempt current, the deadline unpassed and the score written. Those live in PostgreSQL. A Redis winner would have to be copied into PostgreSQL as a second step, and a crash between the two steps would leave two answers to "who won".
- A Redis lock can expire while its holder is still working, so two replicas could both believe they hold it. A row lock lasts exactly as long as its transaction.
- Losing Redis loses no score and changes no winner.

**Reconsider when** one room needs more presses a second than one PostgreSQL row lock can serialise.
