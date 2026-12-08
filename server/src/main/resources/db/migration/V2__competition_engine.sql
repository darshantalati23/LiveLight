ALTER TABLE rooms
    ADD COLUMN participation text NOT NULL DEFAULT 'individual' CHECK (participation IN ('individual', 'team')),
    ADD COLUMN self_select_teams boolean NOT NULL DEFAULT false;
ALTER TABLE rooms DROP CONSTRAINT rooms_timer_kind_check;
ALTER TABLE rooms ADD CHECK (timer_kind IN ('question', 'answer', 'capture'));

ALTER TABLE stages
    ADD COLUMN status text NOT NULL DEFAULT 'UPCOMING' CHECK (status IN ('UPCOMING', 'ACTIVE', 'COMPLETED')),
    ADD COLUMN mode text NOT NULL DEFAULT 'classic' CHECK (mode IN ('classic', 'ranked', 'rebound')),
    ADD COLUMN team_policy text NOT NULL DEFAULT 'any' CHECK (team_policy IN ('any', 'captain', 'selected')),
    ADD COLUMN capture_ms int NOT NULL DEFAULT 750 CHECK (capture_ms BETWEEN 100 AND 5000),
    ADD COLUMN qualify_count int NOT NULL DEFAULT 0 CHECK (qualify_count BETWEEN 0 AND 500);
UPDATE stages s SET status = CASE r.status WHEN 'LIVE' THEN 'ACTIVE' WHEN 'FINISHED' THEN 'COMPLETED' ELSE 'UPCOMING' END
FROM rooms r WHERE r.id = s.room_id AND s.ordinal = 1;
CREATE UNIQUE INDEX stages_one_active ON stages (room_id) WHERE status = 'ACTIVE';

CREATE TABLE teams (
    id uuid PRIMARY KEY,
    room_id uuid NOT NULL REFERENCES rooms ON DELETE CASCADE,
    name text NOT NULL,
    name_key text NOT NULL,
    captain_id uuid,
    selected_id uuid,
    UNIQUE (room_id, name_key),
    UNIQUE (id, room_id)
);
ALTER TABLE participants
    ADD COLUMN team_id uuid,
    ADD FOREIGN KEY (team_id, room_id) REFERENCES teams (id, room_id),
    ADD UNIQUE (id, team_id, room_id);
ALTER TABLE teams
    ADD FOREIGN KEY (captain_id, id, room_id) REFERENCES participants (id, team_id, room_id) DEFERRABLE INITIALLY DEFERRED,
    ADD FOREIGN KEY (selected_id, id, room_id) REFERENCES participants (id, team_id, room_id) DEFERRABLE INITIALLY DEFERRED;
CREATE INDEX participants_team ON participants (team_id) WHERE team_id IS NOT NULL;

-- Reuse each individual's or team's UUID. The ownership checks remain relational.
CREATE TABLE contestants (
    id uuid PRIMARY KEY,
    room_id uuid NOT NULL REFERENCES rooms ON DELETE CASCADE,
    participant_id uuid,
    team_id uuid,
    UNIQUE (id, room_id),
    FOREIGN KEY (participant_id, room_id) REFERENCES participants (id, room_id) ON DELETE CASCADE,
    FOREIGN KEY (team_id, room_id) REFERENCES teams (id, room_id) ON DELETE CASCADE,
    CHECK ((participant_id = id AND team_id IS NULL AND participant_id IS NOT NULL)
        OR (team_id = id AND participant_id IS NULL AND team_id IS NOT NULL))
);
INSERT INTO contestants (id, room_id, participant_id) SELECT id, room_id, id FROM participants;

CREATE TABLE stage_eligibility (
    stage_id uuid NOT NULL,
    contestant_id uuid NOT NULL,
    room_id uuid NOT NULL,
    PRIMARY KEY (stage_id, contestant_id),
    FOREIGN KEY (stage_id, room_id) REFERENCES stages (id, room_id) ON DELETE CASCADE,
    FOREIGN KEY (contestant_id, room_id) REFERENCES contestants (id, room_id) ON DELETE CASCADE
);

ALTER TABLE attempts
    ADD COLUMN mode text NOT NULL DEFAULT 'classic' CHECK (mode IN ('classic', 'ranked', 'rebound')),
    ADD COLUMN answer_position int NOT NULL DEFAULT 1 CHECK (answer_position >= 1),
    ADD UNIQUE (id, room_id, mode);
ALTER TABLE attempts DROP CONSTRAINT attempts_status_check, DROP CONSTRAINT attempts_outcome_check;
ALTER TABLE attempts
    ADD CHECK (status IN ('ARMED', 'CAPTURING', 'BUZZED', 'RESOLVED')),
    ADD CHECK (outcome IN ('CORRECT', 'INCORRECT', 'PARTIAL', 'VOID', 'UNANSWERED', 'PASS', 'EXHAUSTED')),
    ADD CHECK (mode = 'ranked' OR (status <> 'CAPTURING' AND answer_position = 1));

ALTER TABLE buzzes
    ADD COLUMN contestant_id uuid,
    ADD COLUMN mode text NOT NULL DEFAULT 'classic',
    ADD COLUMN position int NOT NULL DEFAULT 1,
    ADD COLUMN judged_by uuid;
UPDATE buzzes SET contestant_id = participant_id;
ALTER TABLE buzzes ALTER COLUMN contestant_id SET NOT NULL;
ALTER TABLE buzzes DROP CONSTRAINT buzzes_attempt_id_key, DROP CONSTRAINT buzzes_result_check;
ALTER TABLE buzzes
    ADD CHECK (result IN ('CORRECT', 'INCORRECT', 'PARTIAL', 'VOID', 'PASS')),
    ADD CHECK (position >= 1 AND (mode = 'ranked' OR position = 1)),
    ADD FOREIGN KEY (attempt_id, room_id, mode) REFERENCES attempts (id, room_id, mode) ON DELETE CASCADE,
    ADD FOREIGN KEY (contestant_id, room_id) REFERENCES contestants (id, room_id),
    ADD UNIQUE (attempt_id, position),
    ADD UNIQUE (attempt_id, contestant_id);

ALTER TABLE sessions ADD COLUMN audit_id uuid NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE score_entries
    ADD COLUMN contestant_id uuid,
    ADD COLUMN round_id uuid,
    ADD COLUMN recorded_by uuid,
    ALTER COLUMN participant_id DROP NOT NULL;
UPDATE score_entries SET contestant_id = participant_id;
UPDATE score_entries e SET round_id = a.round_id FROM buzzes b JOIN attempts a ON a.id = b.attempt_id WHERE e.buzz_id = b.id;
UPDATE score_entries e SET round_id = original.round_id FROM score_entries original WHERE e.reverses_id = original.id;
ALTER TABLE score_entries
    ALTER COLUMN contestant_id SET NOT NULL,
    ADD FOREIGN KEY (contestant_id, room_id) REFERENCES contestants (id, room_id),
    ADD FOREIGN KEY (round_id, room_id) REFERENCES rounds (id, room_id) ON DELETE CASCADE;
CREATE INDEX score_entries_stage ON score_entries (stage_id);

ALTER TABLE rounds ADD UNIQUE (id, stage_id, room_id);
ALTER TABLE buzzes ADD UNIQUE (id, contestant_id, participant_id, room_id);
ALTER TABLE score_entries
    ADD UNIQUE (id, contestant_id, stage_id, room_id),
    ADD CHECK (buzz_id IS NULL OR (participant_id IS NOT NULL AND round_id IS NOT NULL)),
    ADD FOREIGN KEY (round_id, stage_id, room_id) REFERENCES rounds (id, stage_id, room_id),
    ADD FOREIGN KEY (buzz_id, contestant_id, participant_id, room_id) REFERENCES buzzes (id, contestant_id, participant_id, room_id),
    ADD FOREIGN KEY (reverses_id, contestant_id, stage_id, room_id) REFERENCES score_entries (id, contestant_id, stage_id, room_id);
