# Product requirements

LiveLight turns phones into buzzers for quizzes. A host runs the desk, players press, a projector shows the room what is happening. Organisers can keep their events, share the work and look back at what happened.

## Who does what

| Role | Gets in with | Can |
|---|---|---|
| Guest host | A session made with the room, or its recovery key | Run everything in that room |
| Organiser | An account | Run their saved events from any device. Reports, templates, reuse, deletion |
| Co-host | A single-use invitation | What the host allowed, in one room. Never finishing or managing the crew |
| Player | Room code and a name (plus passcode or approval if set) | Say they are ready, buzz |
| Big screen | Room code | See the public view |
| Spectator | Room code, if the host allows spectators | See the public view |
| Administrator | An administrator account, and the password again | Suspend rooms, change platform settings, help with accounts. No scoring or round controls |

## Live

- **Rooms:** joining, passcode, approval, capacity, entry lock, late joining, readiness, removal and rename, reconnection, host recovery.
- **Play:** practice, Classic, Ranked, Rebound, reopening, timers, pause, teams, captain and selected-player rules, stages and qualification.
- **Scores:** correct, incorrect, partial, void, custom, bonus, penalty, correction, undo, three visibility settings.
- **Organising:** accounts, saving a guest event to an account, event list with search, templates, using an event again, deletion.
- **Crew:** nine permissions in three ready-made roles or your own mix. Changes and removal take effect at once.
- **Looking back:** report by person, team and stage; score history; replay; CSV and JSON.
- **Platform:** console, suspension, maintenance, registration and guest settings, limits, audit history.

## Rules that hold

- A player never needs an account. A guest can still host, unless the administrator turns that off.
- Classic gives the first eligible contestant the answer. Ranked gives each contestant one place and moves on after a wrong answer or pass. Rebound reopens the same question without whoever missed.
- Teams share a score. The ledger records who pressed and who judged.
- When several organisers act at once, one answer is scored once and the others are told.
- Reports and replay come from stored results. Looking at them changes nothing.
- Reusing an event copies its setup, never its people, scores or passcode.

## Running it

- One server process, or several identical replicas behind one nginx, with no sticky sessions. PostgreSQL decides everything; Redis carries notices between replicas, presence and shared limits.
- A crashed replica loses nothing committed; its screens reconnect through another as the same people.
- Without Redis, everything still works, and screens say updates may lag. Without PostgreSQL, nothing is decided.

## Demonstration only

The design lab, simulated players and failure scenarios.

## Not built

Email, account transfer, several owners for one event, high availability across machines, formal load benchmarks, rapid-fire, reaction time, multiple choice, knockout, native apps, payments.
