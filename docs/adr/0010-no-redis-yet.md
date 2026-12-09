# 10. No Redis or message broker yet

**Superseded** by [ADR 21](0021-postgresql-decides-redis-tells.md) to [ADR 23](0023-redis-pub-sub.md) in phase 4, which followed the order planned here: outbox relay first, Redis Pub/Sub for fan-out second.

**Context.** Real-time systems often start with Redis or Kafka.

**Options.** Add them now; get one instance right first.

**Decision.** Neither. One instance does not need to tell another anything.

**Consequences.** Fewer parts. The server cannot be scaled sideways yet: two instances would arbitrate correctly but not see each other's connections.

**Reconsider when** one instance is not enough, or we need deploys without a short reconnect. Then: outbox relay first, Redis pub/sub for fan-out second.
