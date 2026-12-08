-- Accounts, ownership, co-hosts, templates, platform settings and the audit log.
-- Existing rooms stay guest rooms and their recovery keys keep working.

CREATE TABLE accounts (
    id            uuid PRIMARY KEY,
    -- Lower case, so one address is one account.
    email         text        NOT NULL UNIQUE CHECK (email = lower(email)),
    name          text        NOT NULL,
    password_hash text        NOT NULL,
    admin         boolean     NOT NULL DEFAULT false,
    disabled      boolean     NOT NULL DEFAULT false,
    created_at    timestamptz NOT NULL
);

CREATE TABLE account_sessions (
    id          uuid PRIMARY KEY,
    -- Replaced when the session gains administrator rights, so an older copy stops working.
    token_hash  text        NOT NULL UNIQUE,
    account_id  uuid        NOT NULL REFERENCES accounts ON DELETE CASCADE,
    created_at  timestamptz NOT NULL,
    expires_at  timestamptz NOT NULL,
    -- Administration needs the password again and then lasts until this time.
    admin_until timestamptz
);
CREATE INDEX account_sessions_account ON account_sessions (account_id);

-- One-time codes an administrator hands over, because LiveLight cannot send email.
CREATE TABLE account_codes (
    code_hash  text PRIMARY KEY,
    -- Null invites someone to register. Set lets that account choose a new password.
    account_id uuid REFERENCES accounts ON DELETE CASCADE,
    expires_at timestamptz NOT NULL
);

ALTER TABLE rooms
    ADD COLUMN owner_id uuid REFERENCES accounts ON DELETE CASCADE,
    -- Fixed when the room is created or claimed, so a new platform setting never shortens an existing room's life.
    ADD COLUMN retention_days int NOT NULL DEFAULT 30 CHECK (retention_days BETWEEN 1 AND 3650),
    ADD COLUMN active_at timestamptz;
-- Every change so far moved expires_at to exactly 30 days later.
UPDATE rooms SET active_at = expires_at - interval '30 days';
ALTER TABLE rooms ALTER COLUMN active_at SET NOT NULL;
CREATE INDEX rooms_owner ON rooms (owner_id, created_at DESC) WHERE owner_id IS NOT NULL;
CREATE INDEX rooms_created ON rooms (created_at DESC);

CREATE TABLE cohosts (
    id                uuid PRIMARY KEY,
    room_id           uuid        NOT NULL REFERENCES rooms ON DELETE CASCADE,
    name              text        NOT NULL,
    role              text        NOT NULL CHECK (role IN ('quizmaster', 'scorekeeper', 'assistant', 'custom')),
    permissions       text[]      NOT NULL,
    -- Cleared when the invitation is used, replaced or revoked.
    invite_hash       text UNIQUE,
    invite_expires_at timestamptz,
    accepted_at       timestamptz,
    revoked_at        timestamptz,
    created_at        timestamptz NOT NULL,
    UNIQUE (id, room_id)
);
CREATE INDEX cohosts_room ON cohosts (room_id);

ALTER TABLE sessions DROP CONSTRAINT sessions_role_check, DROP CONSTRAINT sessions_check;
ALTER TABLE sessions
    ADD COLUMN cohost_id uuid,
    -- Set when an account opened the room. Ending that account session ends this one too.
    ADD COLUMN account_session_id uuid REFERENCES account_sessions ON DELETE CASCADE,
    ADD CONSTRAINT sessions_role_check CHECK (role IN ('HOST', 'COHOST', 'PARTICIPANT')),
    ADD CONSTRAINT sessions_holder_check CHECK ((role = 'PARTICIPANT') = (participant_id IS NOT NULL) AND (role = 'COHOST') = (cohost_id IS NOT NULL)),
    ADD FOREIGN KEY (cohost_id, room_id) REFERENCES cohosts (id, room_id) ON DELETE CASCADE;
CREATE INDEX sessions_account ON sessions (account_session_id) WHERE account_session_id IS NOT NULL;
CREATE INDEX sessions_expiry ON sessions (expires_at);

-- A saved event setup. The same JSON that creates a room, without its passcode.
CREATE TABLE templates (
    id             uuid PRIMARY KEY,
    account_id     uuid        NOT NULL REFERENCES accounts ON DELETE CASCADE,
    name           text        NOT NULL,
    config_version int         NOT NULL DEFAULT 1,
    config         jsonb       NOT NULL,
    updated_at     timestamptz NOT NULL
);
CREATE INDEX templates_account ON templates (account_id);

-- Exactly one row. Null means "use the server's environment variable".
CREATE TABLE platform_settings (
    only_row             boolean PRIMARY KEY DEFAULT true CHECK (only_row),
    maintenance          boolean NOT NULL DEFAULT false,
    guest_rooms          boolean,
    registration         text CHECK (registration IN ('open', 'invite', 'closed')),
    spectators           boolean NOT NULL DEFAULT true,
    max_capacity         int     NOT NULL DEFAULT 500 CHECK (max_capacity BETWEEN 2 AND 500),
    max_active_rooms     int     NOT NULL DEFAULT 500 CHECK (max_active_rooms BETWEEN 1 AND 100000),
    guest_retention_days int     NOT NULL DEFAULT 30 CHECK (guest_retention_days BETWEEN 1 AND 365),
    owner_retention_days int     NOT NULL DEFAULT 180 CHECK (owner_retention_days BETWEEN 1 AND 3650)
);
INSERT INTO platform_settings DEFAULT VALUES;

-- Append-only. No foreign keys: the record outlives the room and the account.
CREATE TABLE audit_log (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    at         timestamptz NOT NULL,
    actor_id   uuid,
    actor      text        NOT NULL,
    action     text        NOT NULL,
    room_code  text,
    detail     text        NOT NULL DEFAULT ''
);
CREATE INDEX audit_log_at ON audit_log (at);
