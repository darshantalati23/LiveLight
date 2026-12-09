# 30. A budget for database connections

**Context.** Each replica has its own connection pool. Three replicas with ten connections each use thirty, not ten.

**Decision.**
- PostgreSQL allows 100 connections, three of them reserved for superusers. Each replica's pool defaults to 10 (`LIVELIGHT_DB_POOL`), so three replicas use at most 30. That leaves room for migrations, backups, `psql` and a fourth replica during an update.
- Inside a replica, commands for one room still queue in memory before taking a connection ([architecture](../architecture.md)), so a crowded room uses one connection at a time on each replica, at most three in all.
- Reports are limited to three at a time per replica.
- The outbox relay and the sweeps use short statements and never hold a connection while calling Redis.
- Socket writers are bounded queues of 64 messages per socket; a socket that falls behind is dropped and reconnects.

**Consequences.** Raising the replica count means checking `replicas × LIVELIGHT_DB_POOL` against `max_connections`. Measured with three replicas at most 31 connections were in use, including the sampler's own.

**Reconsider when** more than about six replicas are needed; then a pooler such as PgBouncer belongs in front of PostgreSQL.
