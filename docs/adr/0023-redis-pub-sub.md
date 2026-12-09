# 23. Redis Pub/Sub, not Streams or Kafka

**Context.** Replicas need a channel for short notices. The notices are hints: each says "read room R again", and the truth is in PostgreSQL.

**Options.**
- Redis Pub/Sub: fire and forget.
- Redis Streams: a durable log with consumer groups.
- Kafka: a durable, partitioned log.
- PostgreSQL LISTEN/NOTIFY: no extra service, but a connection per listener and an 8 KB payload limit.

**Decision.** Redis Pub/Sub on one channel, `livelight:notices`. Every replica subscribes and keeps only the notices about rooms it has screens for. Each replica also hears its own heartbeat every two seconds, which shows that its subscription works. Silence for six seconds puts it in degraded mode.

**Consequences.**
- Simple, fast, and one more container.
- Messages are lost if a subscriber is away. LiveLight does not need them to be durable, because the outbox resends and reconciliation reads the database.
- Every replica hears every notice, which is fine at this scale. One channel per room would cut that traffic at the cost of subscribing and unsubscribing as screens come and go.

**Reconsider when** notices must be durable for consumers other than live screens.
