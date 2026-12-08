# 10. No Redis or message broker yet

**Context.** Real-time systems often start with Redis or Kafka.

**Options.** Add them now; get one instance right first.

**Decision.** Neither. One instance does not need to tell another anything.

**Consequences.** Fewer parts. The server cannot be scaled sideways yet: two instances would arbitrate correctly but not see each other's connections.

**Reconsider when** one instance is not enough, or we need deploys without a short reconnect. Then: outbox relay first, Redis pub/sub for fan-out second.
