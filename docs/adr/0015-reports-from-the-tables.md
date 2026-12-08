# 15. Reports read the tables, not an event store

**Context.** Reports must agree with the scores. The competition is already stored as rows: attempts, buzzes and an append-only score ledger.

**Options.** Full event sourcing; an analytics store; SQL and plain Java over the existing tables.

**Decision.** `ReportService` reads one consistent snapshot of the tables and counts. Every total is a sum of ledger entries.

**Consequences.** Reports work for events played before this phase. Presses that lost were never stored, so reports count accepted buzzes and never "attempts".

**Reconsider when** one report takes longer than a second.
