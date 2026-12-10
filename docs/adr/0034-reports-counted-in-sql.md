# 34. Reports are counted by the database and downloads are streamed

**Context.** Reports read at most 50,000 answers into memory and counted them in Java, so a larger event had wrong totals, accuracy and downloads (LL-005). Raising the cap would only move the failure and the memory use.

**Decision.**
- Every number in a report is counted by PostgreSQL over every row: one grouped query by person, contestant, stage and result, whose result is the size of the roster.
- The report page shows the first 5,000 lines and says when it stops early.
- Downloads are written while they are read: a server-side cursor with a fetch size of 1,000, inside one read-only REPEATABLE READ transaction, so all files of one request agree with each other. Authorization and the file name are checked before the first byte.

**Consequences.** Reports are correct at any size and use flat memory. A download holds one connection for as long as it takes to write (at most two minutes); reports are still limited to three at a time per replica, so they cannot take the connections live play needs.

**Reconsider when** finished events are revisited often enough for report building to show in the measurements; see [ADR 35](0035-no-cache.md).
