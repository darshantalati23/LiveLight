# 9. Live and demonstration are separate builds

**Context.** The browser simulation is useful for rehearsal and design, but must never be mistaken for a real event.

**Options.** Fall back to the simulation when the server is down; a switch in the app; separate modes.

**Decision.** Vite's mode decides: `npm run dev` is live, `npm run demo` is the simulation. The live build contains no simulation code.

**Consequences.** If the server is down, the live app says so. Screens are shared; both sides implement `CompetitionService`.

**Reconsider when** every feature is live. Then the simulation can go.
