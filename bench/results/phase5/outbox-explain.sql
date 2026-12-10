-- Disposable: the V4 outbox table and index, as Flyway creates them.
CREATE TABLE outbox (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY, room_id uuid NOT NULL, room_version bigint NOT NULL,
    kind text NOT NULL CHECK (kind IN ('ROOM', 'ACCESS')), created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    available_at timestamptz NOT NULL DEFAULT clock_timestamp(), attempts int NOT NULL DEFAULT 0, last_error text);
CREATE INDEX outbox_available ON outbox (available_at, id);
-- 30,000 notes held back by failed sends (as after a long Redis outage), then 32 ready ones.
INSERT INTO outbox (room_id, room_version, kind, available_at, attempts)
SELECT gen_random_uuid(), n, 'ROOM', clock_timestamp() + interval '1 hour', 3 FROM generate_series(1, 30000) n;
INSERT INTO outbox (room_id, room_version, kind) SELECT gen_random_uuid(), n, 'ROOM' FROM generate_series(1, 32) n;
ANALYZE outbox;
\echo ===== A. Phase 4 claim: clock_timestamp() in the cutoff
BEGIN;
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF) UPDATE outbox SET available_at = clock_timestamp() + 10000 * interval '1 millisecond', attempts = attempts + 1
WHERE id IN (SELECT id FROM outbox WHERE available_at <= clock_timestamp() ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED)
RETURNING id, room_id, room_version, kind, attempts, (EXTRACT(EPOCH FROM clock_timestamp() - created_at) * 1000)::bigint;
ROLLBACK;
\echo ===== B. Phase 5 claim: statement_timestamp() in the cutoff, lease still from clock_timestamp()
BEGIN;
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF) UPDATE outbox SET available_at = clock_timestamp() + 10000 * interval '1 millisecond', attempts = attempts + 1
WHERE id IN (SELECT id FROM outbox WHERE available_at <= statement_timestamp() ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED)
RETURNING id, room_id, room_version, kind, attempts, (EXTRACT(EPOCH FROM clock_timestamp() - created_at) * 1000)::bigint;
ROLLBACK;
\echo ===== Timing, 200 claims each, warm (ms per claim)
DO $$
DECLARE t0 timestamptz; i int; n int;
BEGIN
  t0 := clock_timestamp();
  FOR i IN 1..200 LOOP
    PERFORM id FROM outbox WHERE available_at <= clock_timestamp() ORDER BY id LIMIT 100;
  END LOOP;
  RAISE NOTICE 'clock_timestamp cutoff: % ms per claim select', round(extract(epoch FROM clock_timestamp() - t0) * 1000 / 200, 3);
  t0 := clock_timestamp();
  FOR i IN 1..200 LOOP
    PERFORM id FROM outbox WHERE available_at <= statement_timestamp() ORDER BY id LIMIT 100;
  END LOOP;
  RAISE NOTICE 'statement_timestamp cutoff: % ms per claim select', round(extract(epoch FROM clock_timestamp() - t0) * 1000 / 200, 3);
END $$;
\echo ===== C. Ordinary load: no backlog, 3 ready (the usual case)
DELETE FROM outbox WHERE available_at > clock_timestamp();
DELETE FROM outbox WHERE id NOT IN (SELECT id FROM outbox ORDER BY id LIMIT 3);
ANALYZE outbox;
BEGIN;
EXPLAIN (ANALYZE, BUFFERS, COSTS OFF) UPDATE outbox SET available_at = clock_timestamp() + 10000 * interval '1 millisecond', attempts = attempts + 1
WHERE id IN (SELECT id FROM outbox WHERE available_at <= statement_timestamp() ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED)
RETURNING id;
ROLLBACK;
