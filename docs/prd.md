# Product requirements: phase 1

LiveLight turns phones into buzzers for quizzes. A host runs the desk, players press, a projector shows the room what is happening.

LiveLight runs on independent devices with Classic, Ranked and Rebound races backed by PostgreSQL. Hosts can run individual or team events through several qualifying stages.

## Who does what

| Role | Gets in with | Can |
|---|---|---|
| Host | A session issued when the room is created, or the recovery key | Run everything in the room |
| Player | Room code and a name (plus passcode or approval if set) | Say they are ready, buzz |
| Big screen | Room code | See the public view |
| Spectator | Room code, if the host allows spectators | See the public view |

## Live in this phase

Room creation, joining, passcode, host approval, capacity, entry lock, late joining, readiness, practice rounds, classic buzzer, reopening a question, correct / incorrect / partial / void / custom points, bonus, penalty, correction, undo, timers, pause, finish, public leaderboard with three visibility settings, player suspension, removal and rename, big-screen scenes, reconnection, host recovery.

## Demonstration only

Co-organisers, detailed reports and replay, duplicating an event, templates, platform administration and the design lab are available in the browser simulation.

## Competition engine

- Classic gives the first eligible contestant the opportunity. Ranked captures one position per contestant and advances after an incorrect answer or pass. Rebound reopens the same question with a fresh attempt ID and excludes a contestant who already answered incorrectly or passed.
- Teams share a score. The ledger records which person buzzed and which host session judged. A stage can admit any member, only the captain or only the selected player.
- Hosts configure upcoming stages, close the active stage after resolving play, and explicitly choose qualified contestants. Suggested ranks include ties at the cut. Overall scores carry forward, while stage standings show entries for the selected stage.

## Not in this phase

Redis, several server instances, a transactional outbox, accounts, cloud deployment, load benchmarks, rapid-fire, multiple choice, knockout.
