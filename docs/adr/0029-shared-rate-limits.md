# 29. Rate limits shared through Redis, failing safe

**Context.** The limits from [ADR 18](0018-limits-for-shared-addresses.md) were counted in each process. Three replicas would allow three times the guesses.

**Options.**
- Keep counts per replica and divide each limit by three.
- A PostgreSQL table.
- Redis counters.

**Decision.** Redis counters: a Lua script runs `INCR` and sets an expiry in one step, so a key can never be left without one. Keys are `livelight:limit:<minute>:<action>:<SHA-256 of the subject>`, and each lives two minutes. The hash keeps addresses and emails out of plain sight, but it is not a secret: a short value such as an IPv4 address can be found by hashing every possible one. A guess that turns out right is refunded by a script that lowers only a count that still exists. A plain `DECR` would create a count with no expiry. If Redis cannot be reached, or has just failed or hung, the replica does not wait: it counts on its own and allows its share of the limit, rounded down and at least one. Together the replicas then allow no more than the limit. The command-per-connection and socket limits stay per replica, because they protect that process.

**Consequences.**
- Sign-in, recovery, passcodes, registration, invitations and room creation are cluster-wide. `ClusterTest` sends 15 recovery guesses over three replicas at once, and exactly 10 are judged.
- Room capacity, the maximum number of running rooms and co-host counts were already checked in PostgreSQL, so they are exact.
- Public screens per room are counted from presence across replicas, approximately. Report slots and socket caps are per replica, as documented.
- Redis runs with a memory cap and evicts only keys that have an expiry. Under an extreme flood a counter could be evicted early, so a limit is not a defence against distributed attacks.
- If Redis comes and goes within one minute, Redis counts and local counts are separate, so up to twice a limit can pass in that minute.
- The share assumes `LIVELIGHT_REPLICAS` is the real number of replicas. Compose sets both from `SERVER_REPLICAS`.
- Wrong passcodes per address are counted only when wrong, and refused once a minute's mistakes reach the limit. Counting every try first and refunding the right ones let a hall of 120 phones, typing the right passcode at the same moment, briefly count over 100 and refuse some of its own players. It showed up on CI's slower runner, once Redis added a round trip to each count. The per-room passcode limit still counts every try first, so a flood of simultaneous guesses stays bounded.

**Reconsider when** limits must survive a Redis restart exactly.
