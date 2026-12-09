# 26. Presence in Redis, per socket, with replica leases

**Context.** A host on replica A must see that a player on replica B is connected.

**Options.**
- Each replica keeps only its own presence.
- Presence in PostgreSQL, with a write on every connect.
- Presence in Redis.

**Decision.** Each room has one Redis hash. Every socket is one field, named by replica and socket, holding what the socket is: host, co-host, a player's id, or a public screen. A replica writes all its fields again every 15 seconds, and the hash expires a minute after the last write. Replicas announce themselves with heartbeats. Fields from a replica unheard for 15 seconds are ignored and removed by whoever reads them next. Rooms are re-sent when a replica disappears.

**Consequences.**
- Closing one tab leaves the person's other tab counted.
- A killed replica's players show as gone within about 20 seconds: the 15-second timeout plus a check every five. `ClusterTest` measures it.
- Presence is advice for screens. It never decides who may buzz, which team someone is in or who wins.
- Redis holds no tokens: socket ids are random and local.
- When Redis is unreachable, a replica shows only its own sockets and marks its screens degraded rather than inventing a count.

**Reconsider when** presence needs to be exact, such as for billing.
