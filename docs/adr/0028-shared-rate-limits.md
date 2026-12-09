# 28. Rate limits shared through Redis, failing safe

**Context.** The limits from [ADR 18](0018-limits-for-shared-addresses.md) were counted in each process. Three replicas would allow three times the guesses.

**Options.**
- Keep counts per replica and divide each limit by three.
- A PostgreSQL table.
- Redis counters.

**Decision.** Redis counters: a Lua script runs `INCR` and sets an expiry in one step, so a key can never be left without one. Keys are `livelight:limit:<minute>:<action>:<hash of the subject>`, so Redis holds no addresses or emails, and each lives two minutes. A guess that turns out right is refunded with `DECR`. If Redis cannot be reached, the client fails at once instead of waiting. Each replica then counts on its own and allows its share of the limit, rounded up, which is never more than the total. The command-per-connection and socket limits stay per replica, because they protect that process.

**Consequences.**
- Sign-in, recovery, passcodes, registration, invitations and room creation are cluster-wide. `ClusterTest` sends 15 recovery guesses over three replicas at once, and exactly 10 are judged.
- Room capacity, the maximum number of running rooms and co-host counts were already checked in PostgreSQL, so they are exact.
- Public screens per room are counted from presence across replicas, approximately. Report slots and socket caps are per replica, as documented.
- Redis runs with a memory cap and evicts only keys that have an expiry. Under an extreme flood a counter could be evicted early, so a limit is not a defence against distributed attacks.

**Reconsider when** limits must survive a Redis restart exactly.
