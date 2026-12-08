# 17. A separate audit log

**Context.** Room history is deleted with the room. Suspensions, settings and account changes must outlive it.

**Options.** Reuse `room_events`; write to log files; one small append-only table.

**Decision.** `audit_log` has an actor id and name, an action, an optional room code and a short detail. It is written in the same transaction as the change. Only administrators can read it and nothing in the app edits it.

**Consequences.** It has no foreign keys, so deleting a room or account keeps the record. It holds no secrets and no network addresses. Entries are deleted after a year.

**Reconsider when** there is a legal duty to prove it was not altered.
