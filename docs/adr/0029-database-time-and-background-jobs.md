# 29. One clock, and background jobs any replica can run

**Context.**
- Deadlines (question timers, answer timers, Ranked capture windows) are decided by whichever replica takes the room lock. Replica clocks can disagree.
- Every replica runs the same scheduled jobs.

**Options for time.**
- Trust each replica's clock and NTP.
- Query `clock_timestamp()` on every command.
- Measure each replica's offset from the database clock and correct by it.

**Decision.**
- Each replica measures its offset from PostgreSQL's `clock_timestamp()` every ten seconds. It takes three round trips and keeps the fastest; the error is half that round trip. All server time goes through this clock (`DatabaseClock`), and commands read it after taking the room lock.
- SQL's `now()` is never used for deadlines: it is when the transaction started, which can be before a long wait for the lock.
- The timer sweep runs on every replica and skips rooms that someone else has locked (`SKIP LOCKED`). The command holding the lock expires the timer itself, and expiry is checked under the lock, so a timer expires once.
- The hourly clean-up is claimed with one conditional `UPDATE` on a `jobs` row (`shared.Jobs`). No leader election.
- Flyway takes a PostgreSQL advisory lock, so replicas started together migrate once. A replica answers its health check only after migrating.

**Consequences.**
- `ClusterTest` runs replicas whose clocks are four seconds fast and four seconds slow. A three-second timer still ends after three seconds, once.
- A Ranked window still closes on time after the replica that opened it is killed.
- Rolling back to an older image does not undo a migration: restore the backup taken before the update ([deployment](../deployment.md)).

**Reconsider when** replicas run on machines far from the database, where a round trip is long.
