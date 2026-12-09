# 25. Repair by reading the database, not by replaying events

**Context.** A notice can be lost: Redis is briefly down, or a replica's subscription drops. If the lost notice was the last change in a room, nothing later would ever bring that room up to date.

**Options.**
- Clients send a "resume from version N" message and the server replays the events since.
- Replicas replay a durable stream.
- Replicas regularly compare their rooms' versions with the database.

**Decision.** Comparison. Every replica runs one query for all the rooms it has screens for, every five seconds while Redis works and every second while it does not. A room found at a higher version is read and sent. After Redis comes back, every room is read at once. A screen that reconnects, to any replica, is first sent the room's full current state, before its controls unlock.

**Consequences.**
- One query per replica per interval, however many rooms or screens.
- No event replay in the protocol: a full snapshot is always correct, including for history from before version 3.
- A screen whose replica cannot hear Redis is told `degraded: true`. It is still correct, but changes made through other replicas may arrive up to a second late.
- Transport recovery is unrelated to the organiser's replay page, which reads the event history.

**Reconsider when** snapshots become too large to send whole.
