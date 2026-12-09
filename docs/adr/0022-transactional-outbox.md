# 22. A transactional outbox for room notices

**Context.** After a commit, the other replicas must learn that a room changed. Publishing to Redis straight after the commit fails if the process dies between the two: the change is saved and nobody hears of it.

**Options.**
- Publish after commit and hope.
- Publish inside the transaction, which tells others about changes that may still roll back.
- Use `room_events` as the source with a delivery table beside it.
- Use a dedicated `outbox` table.

**Decision.** A dedicated `outbox` table, written in the same transaction as the change, just before it commits, so each note carries the room's final version. Each replica runs a relay. The relay:
1. claims a batch with `FOR UPDATE SKIP LOCKED`, moving each row's `available_at` ten seconds into the future;
2. commits the claim and sends the notes to Redis, with no lock or connection held;
3. deletes the notes it sent.

A note is kept rather than deleted when sending fails, and it becomes available again when the claim runs out. That also happens if the relay dies. Notes older than a day are removed with a warning.

`room_events` stays the room's permanent history. Delivery state is short-lived operational data, and revocations need notes that have no room event.

**Consequences.**
- A change and its note commit together, or neither does.
- Notes go to Redis at least once. A relay that dies after sending and before deleting causes the note to be sent again. That is harmless, because replicas ignore versions they have already shown. `ClusterTest` kills a relay in exactly that gap.
- This is not end-to-end exactly-once delivery. Redis Pub/Sub can still lose a note on its way to a replica: see [ADR 25](0025-reconcile-from-snapshots.md).

**Reconsider when** notes must reach systems outside LiveLight; then a log such as Redis Streams or Kafka is worth its weight.
