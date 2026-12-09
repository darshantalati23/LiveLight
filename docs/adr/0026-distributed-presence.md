# 26. Presence in Redis, per socket, with replica leases

**Context.** A host on replica A must see that a player on replica B is connected.

**Options.**
- Each replica keeps only its own presence.
- Presence in PostgreSQL, with a write on every connect.
- Presence in Redis.

**Decision.**
- Each room has one Redis hash. Every socket is one field, named by replica and socket.
- A field holds what the socket is (host, co-host, a player's id, or a public screen) and when its replica last confirmed it, in database time.
- Every replica confirms all its sockets every five seconds.
- A field not confirmed for 15 seconds is ignored. One older than a minute is removed by whoever reads it, and the hash itself expires a minute after the last write.
- Every five seconds each replica compares the presence it last showed with Redis and re-sends any room that differs. That repairs a lost presence notice, and shows a dead replica's sockets as gone.
- Reading needs no list of live replicas. A first version decided "dead" from missed heartbeats, and the independent review found that a replica just started, or just reconnected to Redis, could then erase a live replica's sockets. Leases cannot make that mistake.

**Consequences.**
- Closing one tab leaves the person's other tab counted.
- A killed replica's players show as gone within about 20 seconds: the 15-second lease plus a check every five. `ClusterTest` measures it.
- A socket that closed while Redis was unreachable, or whose removal crossed a confirmation, can be counted for up to 15 seconds more.
- After Redis has been away for more than 15 seconds, others' sockets can look gone for a few seconds, until every replica has confirmed its own again.
- Presence is advice for screens. It never decides who may buzz, which team someone is in or who wins.
- Redis holds no tokens: socket ids are random and local.
- When Redis is unreachable or hangs, a replica shows only its own sockets and marks its screens degraded rather than inventing a count.
- Public screens coming and going send no notice to the other replicas: nobody's view changes.

**Reconsider when** presence needs to be exact, such as for billing.
