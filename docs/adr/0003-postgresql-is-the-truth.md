# 3. PostgreSQL holds the authoritative state

**Context.** Scores must survive a crash, and phones drop off Wi-Fi all the time.

**Options.** Room state in server memory with periodic saves; Redis; PostgreSQL.

**Decision.** Every accepted command is committed to PostgreSQL before anyone hears about it.

**Consequences.** A restart loses nothing. Each command costs a few round trips to the database, which is fine at quiz speed. Only presence lives in memory.

**Reconsider when** measured database time becomes a visible part of buzz delay.
