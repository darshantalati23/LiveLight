# Product requirements: phase 1

LiveLight turns phones into buzzers for quizzes. A host runs the desk, players press, a projector shows the room what is happening.

Phase 1 makes one complete competition real: independent devices, one server, results that survive a restart.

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

These still run in the browser simulation (`npm run demo`) and are hidden in the live app: teams, ranked and rebound modes, several stages and qualification, co-organisers, reports and replay, duplicating an event, templates, platform administration, the design lab.

## Not in this phase

Redis, several server instances, a transactional outbox, accounts, cloud deployment, load benchmarks, rapid-fire, multiple choice, knockout.
