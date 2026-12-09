# 24. Any replica can serve anyone

**Context.** nginx spreads requests and WebSocket upgrades over the replicas.

**Options.** Sticky sessions, which keep each browser on one replica. Stateless replicas, where any of them can serve any request.

**Decision.** No stickiness. Sessions are cookies checked against PostgreSQL, so any replica accepts them. A WebSocket stays on the replica that accepted it; when it drops, the browser reconnects through nginx to whichever replica answers.

**Consequences.**
- A dead replica's screens reconnect elsewhere within seconds. Recovery measured on one machine took a median of 0.75 to 2.6 s and at most 4.6 s; see [testing](../testing.md).
- nginx retries the next replica only if a request could not be sent at all, never a request that may have been processed, so the proxy never sends a command twice. A browser that is unsure resends a non-buzz command with the same id, and PostgreSQL returns the first result ([ADR 8](0008-snapshot-recovery.md)).
- nginx finds the replicas through Docker's DNS and looks again every five seconds, so a replaced replica's new address is used.

**Reconsider when** connections need to be moved between replicas without the client reconnecting.
