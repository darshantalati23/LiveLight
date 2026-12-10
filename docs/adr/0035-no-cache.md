# 35. No cache in front of PostgreSQL, for now

**Context.** The Phase 5 brief invited Redis cache-aside caching where measurements justified it, never for arbitration, eligibility or authorization.

**Decision.** No cache. We measured the candidates ([performance-results](../performance-results.md#caching)):
- A live snapshot is read once per change and replica, and changes every time it is read, so a cache would be invalidated by every write it serves. After [ADR 31](0031-bounded-live-snapshots.md) its read is a few small indexed queries.
- A finished event's report is requested a handful of times, by its organisers only, and is rate-limited.
- Room configuration is read with the room row that must be locked anyway.

Redis also holds coordination data with lifetimes: presence leases and shared limits. It runs with `maxmemory 128mb` and `volatile-lru`, so under pressure it evicts keys with a lifetime. Cache entries in the same Redis would compete with exactly those keys.

**Consequences.** One less thing to invalidate and one less way to serve stale or unauthorised data. Every read is the database's current answer.

**Reconsider when** a measurement shows report or replay reads matter, for example a hosted service where many organisers revisit large finished events. Then: a cache keyed by room id and version, filled only after the authorization check, holding no permissions, with a short lifetime, in a Redis instance of its own or with an eviction policy that cannot touch coordination keys.
