# 18. Limits that allow a whole hall

**Context.** Five hundred phones in one auditorium often share one public address. A normal per-address limit would block the event it protects.

**Options.** Strict per-address limits; CAPTCHA; Redis; counting by whatever identifies the cost.

**Decision.** Failures are counted tightly (passwords, passcodes, keys, unknown codes). Ordinary traffic is limited by session and room, with per-address limits high enough for a full room. nginx adds a coarse limit. Counters are in memory and capped.

**Consequences.** A hall can join at once while guessing stays slow. Someone with many addresses can still make noise, but mostly in one room, because each room queues for one database connection. A restart clears the counters.

**Reconsider when** there is more than one server instance. Done in phase 4: [ADR 29](0029-shared-rate-limits.md) shares the counts through Redis.
