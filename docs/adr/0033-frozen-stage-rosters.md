# 33. A completed stage keeps its roster

**Context.** Standings of a completed stage were worked out again from the people in the room at the moment of reading. Someone who joined during the final appeared, with zero points, in the finished qualifier's table, and could be chosen to advance (audit IND-07). Replay had the same problem with team membership (IND-02).

**Decision.**
- Completing a stage writes its contestants to `stage_roster` under the room lock, with the same rule the live table used a moment before, and records the event seq that completed it (`stages.completed_seq`).
- A completed stage's table lists exactly that roster from then on. Joins and removals do not change it; score corrections change totals.
- Only the roster may advance to the next stage.
- Team assignments record the team id in their history line, so replay rebuilds membership as of any moment.
- Data from before this change is not reconstructed: old stages keep the previous derivation, and replays of old team changes say they are partial.

**Consequences.** One table and one column. Reports, downloads, replay and the live desk all read the same roster. Names remain today's names everywhere; a rename is a correction.

**Reconsider when** stages can be reopened after completion. That would need a rule for whether the roster is rewritten.
