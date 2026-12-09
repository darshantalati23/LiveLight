# 27. Revoking access on every replica

**Context.** Before this change, ending a session closed sockets in the same process. Now the socket may be on another replica.

**Options.**
- Only a Redis notice.
- Check the session in the database on every message.
- Combine a durable note with checks at the points where private data is sent.

**Decision.**
- Every revocation writes an `ACCESS` outbox note in its own transaction: sign-out, password change, disabling an account, recovery, claiming, opening an owned room, changes to a co-host, and deleting a room or account.
- On that note, a replica checks its sockets in the room against PostgreSQL in one query.
- Every broadcast checks the sessions of its recipients in one query before sending any private view.
- Every command checks the session inside its transaction, as before.
- Every 30 seconds each replica checks all its sockets.

**Consequences.**
- A lost notice cannot leave a revoked socket receiving private data: the next state sent to it is checked first, and the 30-second check closes it even if nothing happens.
- On revocation, a socket's waiting messages are thrown away and it accepts no new ones, even from a broadcast that checked the session a moment earlier. One message already being written cannot be recalled, and that is the only in-flight boundary.
- A co-host who loses a permission, but not access, is sent a reduced view next; messages already queued for them still arrive.
- Sockets without a session (projectors and spectators) are not revalidated. A projector opened with an organiser's cookie keeps the public view after that organiser's access ends, and spectator screens stay open if spectators are switched off. Both see only what any spectator could. This predates phase 4.
- Redis is never trusted with privileges.

**Reconsider when** revocation must be instant without any database read.
