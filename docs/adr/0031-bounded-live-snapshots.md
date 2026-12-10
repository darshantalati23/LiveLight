# 31. Live snapshots carry live state, not the whole history

**Context.** Every committed change sends each screen its full role-specific state ([ADR 25](0025-reconcile-from-snapshots.md)). Until Phase 5 the host's state included the room's whole score ledger and event history, read from the database on every change. With one player and nothing else changing, the host's message grew by about 2 KB per question (82,430 bytes after 40 questions in the Phase 4 audit), and so did the database read behind every message.

**Decision.**
- A snapshot carries everything that decides what happens next in full: room, stage, attempt, queue, people, teams, rosters, standings. History is carried in part: the 20 newest ledger entries and log lines, how many entries there are, the entry "Undo last" takes back (however old), the active stage's question outcomes and the number of judged questions.
- Standings come from one grouped query over the append-only ledger (`SUM(delta) GROUP BY stage, contestant`). No second copy of scores is stored.
- Older entries are read on request through `GET /rooms/{code}/scores`, newest first, with `seq` as the cursor so new entries never shift a page. It is authorised like the desk itself.
- Data is read only for the audiences a replica actually has connected.

**Consequences.** A host's message depends on the roster and the stages, not on how long the event has run (measured: −79% at 40 questions, −95% at 200). The price was more statements per snapshot (21 against 14), which made several short events running at once slower. Reading the counts in one statement brought it to 15.9 and narrowed that gap from about 30–50 ms to 16 ms at the median ([results](../performance-results.md#several-rooms-at-once-a-regression-narrowed)); running counters would be the next step if it ever matters. The console has to fetch older history, and does so a page at a time. Every entry stays visible and undoable; reports, replay and downloads still read everything. A snapshot remains complete for what it carries, so the reconnect rule (the first snapshot is the whole truth) is unchanged.

**Reconsider when** an event's ledger reaches tens of thousands of entries on the live path: then a totals table, maintained in the same transaction as each ledger insert and checked against the ledger by a test, would replace the grouped query.
