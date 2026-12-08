-- The rules that must hold under concurrent requests are constraints here,
-- not only checks in Java. See docs/database-design.md.

CREATE TABLE rooms (
    id                  uuid PRIMARY KEY,
    code                text        NOT NULL UNIQUE,
    name                text        NOT NULL,
    status              text        NOT NULL DEFAULT 'LOBBY' CHECK (status IN ('LOBBY', 'LIVE', 'FINISHED')),
    paused              boolean     NOT NULL DEFAULT false,
    suspended           boolean     NOT NULL DEFAULT false,
    locked              boolean     NOT NULL DEFAULT false,
    -- Rises by one with every committed change; also the seq of that change's event.
    version             bigint      NOT NULL DEFAULT 0,
    question_number     int         NOT NULL DEFAULT 1 CHECK (question_number >= 1),
    current_attempt_id  uuid,

    capacity            int         NOT NULL CHECK (capacity BETWEEN 2 AND 500),
    late_join           boolean     NOT NULL,
    require_approval    boolean     NOT NULL,
    passcode_hash       text,
    leaderboard         text        NOT NULL CHECK (leaderboard IN ('live', 'between-rounds', 'hidden')),
    spectators          boolean     NOT NULL,
    question_seconds    int         NOT NULL CHECK (question_seconds BETWEEN 0 AND 600),
    answer_seconds      int         NOT NULL CHECK (answer_seconds BETWEEN 0 AND 600),
    recovery_key_hash   text        NOT NULL,

    scene               text        NOT NULL DEFAULT 'auto',
    announcement        text        NOT NULL DEFAULT '',
    hide_scores         boolean     NOT NULL DEFAULT false,

    -- One timer per room. ends_at is set while it runs, null while held or expired.
    timer_kind          text        CHECK (timer_kind IN ('question', 'answer')),
    timer_total_ms      bigint      NOT NULL DEFAULT 0,
    timer_remaining_ms  bigint      NOT NULL DEFAULT 0,
    timer_ends_at       timestamptz,
    timer_held_by_pause boolean     NOT NULL DEFAULT false,

    created_at          timestamptz NOT NULL,
    started_at          timestamptz,
    finished_at         timestamptz,
    expires_at          timestamptz NOT NULL,
    CHECK (timer_ends_at IS NULL OR timer_kind IS NOT NULL)
);
-- The timer sweep runs four times a second and should only see running timers.
CREATE INDEX rooms_running_timer ON rooms (timer_ends_at) WHERE timer_ends_at IS NOT NULL;
CREATE INDEX rooms_expiry ON rooms (expires_at);

CREATE TABLE stages (
    id               uuid PRIMARY KEY,
    room_id          uuid NOT NULL REFERENCES rooms ON DELETE CASCADE,
    ordinal          int  NOT NULL,
    name             text NOT NULL,
    questions        int  NOT NULL CHECK (questions BETWEEN 1 AND 100),
    points_correct   int  NOT NULL CHECK (points_correct BETWEEN 0 AND 10000),
    points_incorrect int  NOT NULL CHECK (points_incorrect BETWEEN -10000 AND 0),
    points_partial   int  NOT NULL CHECK (points_partial BETWEEN 0 AND 10000),
    UNIQUE (room_id, ordinal),
    UNIQUE (id, room_id)
);

CREATE TABLE participants (
    id        uuid PRIMARY KEY,
    room_id   uuid        NOT NULL REFERENCES rooms ON DELETE CASCADE,
    name      text        NOT NULL,
    name_key  text        NOT NULL,
    status    text        NOT NULL CHECK (status IN ('PENDING', 'ACTIVE', 'SUSPENDED', 'REMOVED')),
    ready     boolean     NOT NULL DEFAULT false,
    joined_at timestamptz NOT NULL,
    UNIQUE (id, room_id)
);
-- A removed player's name becomes free again.
CREATE UNIQUE INDEX participants_name ON participants (room_id, name_key) WHERE status <> 'REMOVED';

-- A round is one question being played. Question numbers are labels; ids are identity.
CREATE TABLE rounds (
    id              uuid PRIMARY KEY,
    room_id         uuid        NOT NULL REFERENCES rooms ON DELETE CASCADE,
    stage_id        uuid        NOT NULL,
    question_number int         NOT NULL,
    practice        boolean     NOT NULL,
    created_at      timestamptz NOT NULL,
    FOREIGN KEY (stage_id, room_id) REFERENCES stages (id, room_id) ON DELETE CASCADE,
    UNIQUE (id, room_id)
);
CREATE UNIQUE INDEX rounds_question_once ON rounds (stage_id, question_number) WHERE NOT practice;
CREATE INDEX rounds_room ON rounds (room_id);

-- An attempt is one opening of the buzzer. Reopening a question adds another.
CREATE TABLE attempts (
    id        uuid PRIMARY KEY,
    room_id   uuid        NOT NULL,
    round_id  uuid        NOT NULL,
    number    int         NOT NULL CHECK (number >= 1),
    status    text        NOT NULL CHECK (status IN ('ARMED', 'BUZZED', 'RESOLVED')),
    outcome   text        CHECK (outcome IN ('CORRECT', 'INCORRECT', 'PARTIAL', 'VOID', 'UNANSWERED')),
    opened_at timestamptz NOT NULL,
    FOREIGN KEY (round_id, room_id) REFERENCES rounds (id, room_id) ON DELETE CASCADE,
    UNIQUE (round_id, number),
    UNIQUE (id, room_id),
    CHECK ((status = 'RESOLVED') = (outcome IS NOT NULL))
);
CREATE INDEX attempts_room ON attempts (room_id);
ALTER TABLE rooms ADD FOREIGN KEY (current_attempt_id, id) REFERENCES attempts (id, room_id)
    DEFERRABLE INITIALLY DEFERRED;

-- Accepted buzzes only. UNIQUE (attempt_id) is the last line of defence:
-- two winners of one attempt cannot both be committed.
CREATE TABLE buzzes (
    id             uuid PRIMARY KEY,
    room_id        uuid        NOT NULL,
    attempt_id     uuid        NOT NULL UNIQUE,
    participant_id uuid        NOT NULL,
    offset_ms      bigint      NOT NULL,
    accepted_at    timestamptz NOT NULL,
    result         text        CHECK (result IN ('CORRECT', 'INCORRECT', 'PARTIAL', 'VOID')),
    points         int,
    judged_at      timestamptz,
    FOREIGN KEY (attempt_id, room_id) REFERENCES attempts (id, room_id) ON DELETE CASCADE,
    FOREIGN KEY (participant_id, room_id) REFERENCES participants (id, room_id) ON DELETE CASCADE,
    UNIQUE (id, room_id),
    CHECK ((result IS NULL) = (judged_at IS NULL))
);
CREATE INDEX buzzes_participant ON buzzes (participant_id);

-- Append-only. A mistake is fixed by another entry, never by changing this one.
CREATE TABLE score_entries (
    id              uuid PRIMARY KEY,
    room_id         uuid        NOT NULL,
    seq             bigint      NOT NULL,
    participant_id  uuid        NOT NULL,
    stage_id        uuid        NOT NULL,
    question_number int         NOT NULL,
    -- Set when the points come from judging an answer: one answer, one entry.
    buzz_id         uuid        UNIQUE,
    reverses_id     uuid        UNIQUE,
    action          text        NOT NULL CHECK (action IN ('correct', 'incorrect', 'partial', 'bonus', 'penalty', 'correction', 'undo')),
    delta           int         NOT NULL CHECK (delta <> 0),
    note            text        NOT NULL DEFAULT '',
    created_at      timestamptz NOT NULL,
    FOREIGN KEY (participant_id, room_id) REFERENCES participants (id, room_id) ON DELETE CASCADE,
    FOREIGN KEY (stage_id, room_id) REFERENCES stages (id, room_id) ON DELETE CASCADE,
    FOREIGN KEY (buzz_id, room_id) REFERENCES buzzes (id, room_id) ON DELETE CASCADE,
    UNIQUE (id, room_id),
    FOREIGN KEY (reverses_id, room_id) REFERENCES score_entries (id, room_id) ON DELETE CASCADE,
    CHECK ((action = 'undo') = (reverses_id IS NOT NULL))
);
CREATE INDEX score_entries_room ON score_entries (room_id, seq);
CREATE INDEX score_entries_participant ON score_entries (participant_id);

-- Only the SHA-256 of a session token is stored.
CREATE TABLE sessions (
    token_hash     text PRIMARY KEY,
    room_id        uuid        NOT NULL REFERENCES rooms ON DELETE CASCADE,
    role           text        NOT NULL CHECK (role IN ('HOST', 'PARTICIPANT')),
    participant_id uuid,
    created_at     timestamptz NOT NULL,
    expires_at     timestamptz NOT NULL,
    revoked_at     timestamptz,
    FOREIGN KEY (participant_id, room_id) REFERENCES participants (id, room_id) ON DELETE CASCADE,
    CHECK ((role = 'PARTICIPANT') = (participant_id IS NOT NULL))
);
CREATE INDEX sessions_room ON sessions (room_id);

-- The first answer given to each command id. The key includes the actor, so one
-- client can neither read nor block another client's command ids.
CREATE TABLE processed_commands (
    room_id      uuid        NOT NULL REFERENCES rooms ON DELETE CASCADE,
    actor        text        NOT NULL,
    command_id   uuid        NOT NULL,
    request_hash text        NOT NULL,
    -- Null when accepted.
    rejection    text,
    detail       text,
    room_version bigint      NOT NULL,
    created_at   timestamptz NOT NULL,
    PRIMARY KEY (room_id, actor, command_id)
);
CREATE INDEX processed_commands_age ON processed_commands (created_at);

-- Immutable history, written in the same transaction as the change it records.
CREATE TABLE room_events (
    room_id    uuid        NOT NULL REFERENCES rooms ON DELETE CASCADE,
    seq        bigint      NOT NULL,
    id         uuid        NOT NULL UNIQUE,
    kind       text        NOT NULL,
    command_id uuid,
    -- What the event log shows: text, question, attempt, phase, and who or what it was about.
    data       jsonb       NOT NULL,
    created_at timestamptz NOT NULL,
    PRIMARY KEY (room_id, seq)
);
