-- Who took part in each stage, written once, when the stage completes (IND-07).
-- Before this, a completed stage's standings were worked out again from the people in the
-- room *now*, so someone who joined during the final appeared in the finished qualifier.
-- Only adds: V1 to V4 are unchanged, and nothing existing changes meaning.

CREATE TABLE stage_roster (
    stage_id      uuid NOT NULL,
    contestant_id uuid NOT NULL,
    room_id       uuid NOT NULL,
    PRIMARY KEY (stage_id, contestant_id),
    FOREIGN KEY (stage_id, room_id) REFERENCES stages (id, room_id) ON DELETE CASCADE,
    FOREIGN KEY (contestant_id, room_id) REFERENCES contestants (id, room_id) ON DELETE CASCADE
);
-- Snapshots read every roster of one room at once.
CREATE INDEX stage_roster_room ON stage_roster (room_id);

-- The room version (and event seq) at which the stage completed, so a replay of an earlier
-- moment knows the stage was still open then. Null for stages completed before V5: their
-- roster was never recorded, and they keep the old derivation rather than an invented one.
ALTER TABLE stages ADD COLUMN completed_seq bigint;
