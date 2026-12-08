# Database design

PostgreSQL, created by Flyway from [`V1__initial_schema.sql`](../server/src/main/resources/db/migration/V1__initial_schema.sql). Access is plain SQL through Spring's `JdbcClient`; there is no ORM.

```mermaid
erDiagram
  rooms ||--|{ stages : has
  rooms ||--o{ participants : has
  rooms ||--o{ sessions : "is entered by"
  rooms ||--o{ room_events : records
  rooms ||--o{ processed_commands : remembers
  stages ||--o{ rounds : contains
  rounds ||--|{ attempts : "is opened as"
  attempts ||--o| buzzes : "is won by"
  buzzes ||--o| score_entries : "is scored as"
  participants ||--o{ score_entries : earns
```

## Constraints that carry the rules

| Constraint | Why |
|---|---|
| `buzzes UNIQUE (attempt_id)` | Two winners cannot both commit, even if application code is wrong |
| `(x_id, room_id)` foreign keys | A buzz or score can never mix two rooms |
| `score_entries UNIQUE (buzz_id)` | One answer is scored once |
| `score_entries UNIQUE (reverses_id)` | One entry is undone once |
| `rounds` unique stage and question, where not practice | A question is played once |
| `participants` unique room and `name_key`, where not removed | No two players with one name; a removed player's name is free again |
| `processed_commands` primary key (room, actor, command id) | A retry finds the first result |
| `room_events` primary key (room, seq) | History has no gaps overwritten or numbers shared |

Teams are not modelled. When they go live, buzzes and scores gain a `team_id`. Ranked mode would replace `UNIQUE (attempt_id)` with `UNIQUE (attempt_id, position)`.

## Indexes

Foreign keys used when building a snapshot are indexed by `room_id`. `rooms (timer_ends_at)` is partial, so the timer sweep only touches rooms with a running timer. `rooms (expires_at)` serves the retention job.

## Retention

Every change moves `expires_at` to 30 days ahead. An hourly job deletes expired rooms and everything in them, and command results older than a day.
