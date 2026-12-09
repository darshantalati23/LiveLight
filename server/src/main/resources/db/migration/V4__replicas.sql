-- Several replicas of the server share this database. See docs/adr/0022 and 0028.
-- Only adds: nothing that exists changes meaning.

-- Notes that a room changed, written in the same transaction as the change and then
-- sent to Redis by a relay. Deleted once sent. No foreign key: a note about a deleted
-- room must still go out, so that its screens learn it is gone.
CREATE TABLE outbox (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    room_id      uuid        NOT NULL,
    -- The room's version when the change committed; -1 if the room was deleted.
    room_version bigint      NOT NULL,
    -- ACCESS asks replicas to check the sessions of their sockets in this room.
    kind         text        NOT NULL CHECK (kind IN ('ROOM', 'ACCESS')),
    created_at   timestamptz NOT NULL DEFAULT clock_timestamp(),
    -- A relay that claims a note moves this into the future. If the relay dies, the note
    -- becomes available again by itself; nothing has to notice the death.
    available_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    attempts     int         NOT NULL DEFAULT 0,
    last_error   text
);
CREATE INDEX outbox_available ON outbox (available_at, id);

-- Background jobs that every replica schedules and one at a time runs (shared.Jobs).
CREATE TABLE jobs (
    name        text PRIMARY KEY,
    next_run_at timestamptz NOT NULL
);
INSERT INTO jobs (name, next_run_at) VALUES ('clean-up', '-infinity');
