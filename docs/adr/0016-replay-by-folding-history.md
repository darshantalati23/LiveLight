# 16. Replay folds history up to a point

**Context.** Organisers want to step through a finished event. Rebuilding every field of the old screens would need event sourcing.

**Options.** Store a snapshot per event; event-source everything; rebuild only what replay shows.

**Decision.** Each event now also stores its action, actor, attempt and the people it changed. Replay at event N adds up the ledger to N and folds roster changes to N. The timeline is fetched in pages and one state at a time.

**Consequences.** Nothing extra is stored per event, and replay cannot change anything because it only reads. Older events lack the new fields: scores are still exact, but people removed later are missing, and the screen says the history is partial. Names appear as they are now.

**Reconsider when** replay must show exactly what each phone displayed.

**Phase 5.** Team membership is now folded too: assignments record their team, so a moment shows the teams as they were ([ADR 33](0033-frozen-stage-rosters.md)). Assignments from before that have no team recorded, and the moment says it is partial.
