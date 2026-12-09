# Database design

PostgreSQL is managed by Flyway. [V2](../server/src/main/resources/db/migration/V2__competition_engine.sql) keeps V1 intact and backfills individual contestants, Classic attempts and scoring attribution from existing rows. Access uses plain SQL through Spring's `JdbcClient`.

```mermaid
erDiagram
  rooms ||--|{ stages : has
  rooms ||--o{ participants : has
  rooms ||--o{ sessions : "is entered by"
  rooms ||--o{ room_events : records
  rooms ||--o{ processed_commands : remembers
  stages ||--o{ rounds : contains
  rounds ||--|{ attempts : "is opened as"
  rooms ||--o{ teams : has
  teams o|--o{ participants : groups
  rooms ||--o{ contestants : ranks
  stages ||--o{ stage_eligibility : admits
  contestants ||--o{ stage_eligibility : qualifies
  attempts ||--o{ buzzes : orders
  participants ||--o{ buzzes : presses
  contestants ||--o{ buzzes : receives
  buzzes ||--o| score_entries : "is scored as"
  contestants ||--o{ score_entries : earns
```

[V3](../server/src/main/resources/db/migration/V3__event_management.sql) only adds. Existing rooms stay guest rooms with their 30 days, their keys keep working and nobody is signed out.

```mermaid
erDiagram
  accounts ||--o{ account_sessions : "signs in"
  accounts ||--o{ account_codes : "may reset with"
  accounts ||--o{ templates : saves
  accounts o|--o{ rooms : owns
  account_sessions o|--o{ sessions : "opened"
  rooms ||--o{ cohosts : "is helped by"
  cohosts ||--o{ sessions : "enters with"
  rooms ||--o{ sessions : "is entered by"
  audit_log {
    text actor
    text action
    text room_code
  }
  platform_settings {
    boolean only_row
  }
```

`audit_log` has no foreign keys, so it outlives the rooms and accounts it mentions.

[V4](../server/src/main/resources/db/migration/V4__replicas.sql) adds two tables for running several replicas, and changes nothing that exists.

| Table | Holds | Kept |
|---|---|---|
| `outbox` | "Room R is at version V" notes, written in the change's transaction, sent to Redis by a relay ([ADR 22](adr/0022-transactional-outbox.md)) | Until sent; at most a day if Redis never comes back |
| `jobs` | When each background job may next run, so one replica at a time runs it ([ADR 29](adr/0029-database-time-and-background-jobs.md)) | One row per job |

`outbox` has no foreign key to `rooms`: a note about a deleted room must still go out. `outbox (available_at, id)` serves the relay's `FOR UPDATE SKIP LOCKED` claim.

Replicas started together on an empty or older database migrate once: Flyway holds a PostgreSQL advisory lock while it migrates, and a replica answers its health check only afterwards. A rolled-back image does not undo a migration; restore the backup taken before the update.

## Constraints that carry the rules

| Constraint | Why |
|---|---|
| `buzzes UNIQUE (attempt_id, position)` plus attempt-mode FK and position check | Classic and Rebound can only use position 1. Ranked can use consecutive positions assigned by the server |
| `buzzes UNIQUE (attempt_id, contestant_id)` | Two members of the same team cannot both enter a Ranked queue |
| Partial unique index on active stages | At most one stage runs in a room |
| `(x_id, room_id)` foreign keys | A buzz or score can never mix two rooms |
| `score_entries UNIQUE (buzz_id)` | One answer is scored once |
| `score_entries UNIQUE (reverses_id)` | One entry is undone once |
| `rounds` unique stage and question, where not practice | A question is played once |
| `participants` unique room and `name_key`, where not removed | No two players with one name; a removed player's name is free again |
| `processed_commands` primary key (room, actor, command id) | A retry finds the first result |
| `accounts.email` unique and lower case | One address, one account |
| `sessions_holder_check` | A session is a host, one co-host or one player, never a mixture |
| `cohosts.invite_hash` unique, cleared on use | An invitation works once |
| `sessions.account_session_id` cascade | Signing out ends the rooms it opened |
| `platform_settings.only_row` | There is exactly one row, which also serves as the lock for making the first administrator |
| `room_events` primary key (room, seq) | History has no gaps overwritten or numbers shared |

A contestant owns an individual participant or a team. It shares that entity's UUID. Buzzes preserve both the contestant and the person who pressed. Score entries reference the same ownership as the judged buzz and store the stage, optional round and host-session audit ID. Reversals retain the original owner's stage. Existing sessions receive random audit IDs, and historic actions keep their earlier attribution.

## Indexes

Foreign keys used when building a snapshot are indexed by `room_id`. `rooms (timer_ends_at)` is partial, so the timer sweep only touches rooms with a running timer. `rooms (expires_at)` serves the retention job.

## Retention

Every change moves `expires_at` to `retention_days` ahead: 30 for guest rooms and 180 for owned ones, unless the administrator changed it before the room was made or claimed. An hourly job, claimed by one replica at a time, deletes expired rooms with everything in them, expired sessions and codes, command results older than a day and audit entries older than a year.
