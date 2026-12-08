# 8. Reconnect with a full snapshot

**Context.** A returning phone must catch up correctly.

**Options.** Replay missed events; send the whole current view.

**Decision.** Send the whole view on connect and after each change, with a version.

**Consequences.** No client-side merging, so no merge bugs. Messages are larger than they need to be; the host's grows with the log.

**Reconsider when** snapshot size or rate shows up in measurements. `room_events.seq` is ready for replay.
