# ADR 0011 — Share the room lifecycle across competition modes

## Decision

Keep a contestant table with one checked owner, either a person or a team. Reference that ID in both buzzes and ledger entries. Keep the contributing participant separately on judged answers. Lobby membership locks when the event starts so a later assignment cannot transfer points.

Persist the attempt's mode. Require each buzz's mode to match the attempt. Use a unique position per attempt and restrict Classic and Rebound to position one. A separate unique key prevents any contestant occupying two Ranked positions. All three modes share adjudication and scoring records.

Ranked capture replaces the thinking timer when the first buzz commits. The deadline is exclusive. The timer sweep and commands share the expiry rule. Passing or missing advances the current opportunity, which Ranked judgements name by buzz UUID. Rebound opens a new attempt UUID under the same round and derives exclusions from earlier incorrect answers or passes.

Pin settings at stage activation. Require the host to confirm a set of qualifiers for the next stage, then persist that set alongside activation. Aggregate the ledger across stages for overall standings. Filter by stage for local standings. A reversal references its original score and stage.

## Trade-offs

The modes share most transitions and differ at capture, reopen and adjudication. Explicit branches keep those differences close to the shared transaction. Separate strategy classes become worthwhile if future modes need substantially different transitions. The room row serializes one room at a time and the process-local queue protects the connection pool. PostgreSQL constraints remain effective if a caller bypasses that queue.
