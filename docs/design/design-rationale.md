# Design rationale

## Direction

Three directions were mocked up (see `/design/concepts`): **Rack** (broadcast equipment), **Showtime** (game show) and **Scoresheet** (typography and ruled paper). The comparison is on that page. The product is **Signal Desk**, which takes:

- Rack's state-driven control surface and labelled keys,
- Showtime's tactile buzzer and theatrical projector, and nowhere else,
- Scoresheet's paper surface, ruled rankings and append-only record.

## Identity

- **Signal bar.** A row of lamps that states what the competition is doing, drains as the countdown, and appears on the desk, phone, projector and spectator view. It replaces badges and banners.
- **Three signal colours** mean the same thing everywhere: lime is open or correct, amber is held or pending, red is closed, wrong or destructive. Every state also has words, and usually an icon or shape.
- **Archivo**, using its width axis: condensed for scores, names and timers; normal for text. **IBM Plex Mono** only for room codes and keys. Tabular figures keep numbers from shifting.
- **Mark:** a lamp dome on a base.

## Decisions worth knowing

| Decision | Reason |
|---|---|
| The homepage is the entry point, not a pitch | A participant sees the code field without scrolling at 360×640 |
| The illustration on the homepage is a working practice buzzer | It explains the product by doing it |
| Keyboard shortcuts click the visible key | A shortcut can never do something the host cannot see; permissions apply automatically |
| No confirmation for routine actions; one for finishing and one for removing a person | Speed during a round; care where it cannot be undone |
| "Sending your buzz…" is its own state | A press is a request. Only the server declares a winner |
| Timing is labelled "server received it", never reaction time | Network and device delay are included |
| Scores are only ever appended | Undo and correction are visible entries, not deletions |
| Dark phone and projector, light desk | Less glare in a hall; the desk is read for an hour |
| The side panel does not cover the desk | Checking teams or scores never loses your place |
| People and standings are tables | Scannable at 200 entries; no card grid |

## How the research reports were used

The two reports concerned a road-safety data site, not live events, so only transferable points were applied. Their evidence does not show that this design works. What was kept is in [UX principles](ux-principles.md).

| Point carried over | Applied as |
|---|---|
| "Looks AI-made" is mostly many defaults together, or incoherence; no single technique | One system, one motif; cards, gradients and pills not used as defaults |
| Familiar conventions help task completion | Ordinary forms, tables, radio groups and admin navigation |
| Layout should differ by purpose | Four distinct shells for desk, phone, projector, admin |
| Caveats belong beside the claim | Notes next to timings, demo data, unavailable metrics |
| Avoid invented testimonials, personas and statistics | None. Sample names are tagged "demo", sample events "(sample)" |
| Show a worked example before a long form | Practice buzzer on the homepage; defaults and live summary in setup |
| Errors need a way forward | Every rejection has a cause and a next step |

## References actually looked at

Quizado's public page (join-by-QR, latecomers joining mid-game, a "what next" cue for the host) and the GOV.UK error message and error summary guidance (keep input, say how to fix). The Multibuzzer page returned no readable content. Mentimeter, OBS Studio and Linear were not studied for this build. No product's layout or assets were copied.

## Quality review against the brief

| Question | Finding |
|---|---|
| Homepage says what it is and lets you join at once? | Yes, checked at 360 px and desktop |
| Can a first-time player join and buzz unaided? | Designed for it. **Not tested with a person** |
| Ten questions without navigating? | Yes. Run by script: three keystrokes a question, no dialogs |
| Is the state and next action obvious? | One lead key per state and a headline; judged by the designer only |
| Corrections, drops, invalid actions, interruptions? | Covered; see `/design/states` and the scenario page |
| Usable on phone and laptop? | Checked at 360, 375, 1024, 1280 and 1366 px. 768 px and a real phone not checked |
| Projector readable from the back? | Large type in container units. **Not checked on a projector** |
| Contrast | Main text and state pairs compute at 4.9:1 or better; control borders 3.4:1 |

## Known limits

- No settings editor after creation, apart from stages, team buzz policy, entry lock and the screen.
- A co-host's permissions can't be edited; revoke and invite again.
- The projector leaderboard shows overall standings, not a stage's alone.
- No full screen-reader pass; the lamp bar is decorative to assistive technology and the text carries state.
- Retention is stated but not enforced by the mock.
- Sound and vibration exist on the player phone only.
