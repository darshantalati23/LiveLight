# WebSocket protocol, version 1

## Teams, stages and competition attempts

Commands keep the version 1 envelope and receive the existing acknowledgement.

| Command | Role | Payload |
|---|---|---|
| `team.save` / `team.remove` | Host | Save accepts `name` and optional `teamId`. Remove names an unused `teamId` |
| `team.assign` | Host | `participantIds` or `participantId`, optional `teamId` to assign |
| `team.select` | Participant | `teamId`, with the participant identified by the session |
| `team.captain` / `team.player` | Host | `teamId` and optional `participantId` |
| `stage.save` | Host | Optional `stageId`, name, mode, teamPolicy, questions, correct, incorrect, partial, captureMs and qualifyCount |
| `stage.complete` | Host | `stageId`, after play and timers settle |
| `stage.advance` | Host | Completed `stageId`, `nextStageId` and explicitly chosen `contestantIds` |
| `round.arm` | Host | `practice` and current `stageId`. Stage ID is required beyond the first stage |
| `judge` | Host | Envelope `attemptId`, result and optional points. Ranked requires the active `buzzId` |
| `score.adjust` | Host | `contestantId`, current `stageId`, delta, action and note. Classic accepts the old participant ID field |
| `timer.start` / `timer.hold` / `timer.add` | Host | Timer settings and current `stageId` with envelope `attemptId` when attached to an attempt. Ranked answer timers require the active `buzzId` |

`capturing` is a game phase. `timer.kind` can be `capture`. `pass` is a judgement and `exhausted` is a Ranked outcome. Host queue rows include position, contestant and contributing participant. A participant gets their own authoritative queue position. A reconnect recovers the latest committed version without replaying a buzzer press.

`/api/v1/rooms/{code}/live?role=host|cohost|participant|display|spectator`

Raw WebSocket, one JSON object per text message, 24 KB at most from a client. The session cookie is sent with the handshake; a wrong `Origin` is refused with 403.

## Client to server

```json
{ "v": 1, "id": "9f0c…uuid", "type": "buzz", "room": "QK7TD", "attemptId": "5b1e…uuid", "payload": {} }
```

| Role | Type | Payload | Needs `attemptId` |
|---|---|---|---|
| Player | `buzz` | | Yes |
| Player | `ready` | `ready` | |
| Host | `event.start`, `event.finish` | | |
| Host | `event.pause` | `paused` | |
| Host | `round.arm` | `practice` | |
| Host | `round.close`, `round.reopen`, `round.next` | | Yes |
| Host | `judge` | `result`, optional `points` | Yes |
| Host | `score.adjust` | `participantId`, `delta`, `action`, `note` | |
| Host | `score.undo` | `entryId` | |
| Host | `timer.start` / `timer.hold` / `timer.add` | `seconds` / `held` / `seconds` | |
| Host | `entries.lock` | `locked` | |
| Host | `participant.status` | `ids`, `status` (`active`, `suspended`, `removed`) | |
| Host | `participant.rename` | `participantId`, `name` | |
| Host | `display.set` | any of `scene`, `announcement`, `hideScores` | |

**Co-hosts** send the same commands as the host. Each needs [its permission](architecture.md#who-may-do-what), and a refusal is `FORBIDDEN`. They receive the host view with `you` (name and permissions). Without a permission that needs scores, they get scores only when the room does. Changed permissions arrive with the next snapshot, and removal closes the connection with 4401.

There is no participant id in `buzz` or `ready`: the session says who is pressing. Display and spectator connections cannot send commands.

## Server to client

**Acknowledgement**, only to the sender:

```json
{ "v": 1, "kind": "ack", "commandId": "9f0c…", "status": "rejected", "code": "BEATEN",
  "detail": null, "duplicate": false, "roomVersion": 41, "serverTime": 1765180000000 }
```

`duplicate: true` means this command id was already handled and this is the first answer again. The same id with different content is rejected with `COMMAND_ID_CONFLICT`.

**Event**, after every committed change and when presence changes:

```json
{ "v": 1, "kind": "event", "type": "room.snapshot", "eventId": "…", "room": "QK7TD",
  "version": 42, "serverTime": 1765180000100, "causedBy": "9f0c…", "payload": { }, "degraded": false }
```

`degraded: true` means the replica sending this cannot hear the others through Redis. The state is still correct and every command is still decided in PostgreSQL, but changes made through another replica may arrive up to a second late. Screens say so. `instance`, the replica's name, is added only when the server runs with `LIVELIGHT_DIAGNOSTICS=true`, for tests.

`serverTime` is the database's clock, as every replica reads it ([ADR 28](adr/0028-database-time-and-background-jobs.md)), so it does not jump when a client reconnects to another replica.

`version` rises by one with each committed change. Several quick changes may arrive as one snapshot. The payload is the host, player or public view.

**What a host or co-host view carries (Phase 5).** The live state in full, and history only in part, so a message's size depends on the roster and the stages, not on how many questions have been played:

| Field | Holds |
|---|---|
| `scores` | the 20 newest ledger entries, oldest first. Each says `reversed: true` once an undo took it back |
| `scoreCount` | how many ledger entries there are in all |
| `undoable` | the entry "Undo last" would take back, however old, or null |
| `log` | the 20 newest lines of history, oldest first, with the fields the desk shows (`text`, `by`, `question`, `attempt`, `phase`, `practice`, `participantId`, `result`, `stageId`) |
| `outcomes` | `"answered"` or `"missed"` by question number, for the active stage |
| `judgedQuestions` | questions with a judged answer, over the whole event |

Standings and stage tables are complete: PostgreSQL adds up the whole ledger for every snapshot. Older ledger entries come from `GET /rooms/{code}/scores` ([REST](api-contract.md#reports)); the whole history from the replay timeline. A co-host who cannot see scores gets none of `scores`, `undoable` or `outcomes`, and their `log` leaves out judging and scoring lines, so it may hold fewer than 20. Empty fields of ledger entries and log lines are left out of the message.

**Heartbeat** every 10 s: `{ "v": 1, "kind": "heartbeat", "serverTime": … }`. The server also sends protocol pings and drops a connection silent for 35 s.

**Error** for a message that cannot be read as a command: `{ "v": 1, "kind": "error", "code": "MALFORMED", "detail": "…" }`.

## Close codes

| Code | Meaning | Client |
|---|---|---|
| 4401 | No valid session for this role | Stops; offers joining or recovery |
| 4403 | Spectating is off | Stops |
| 4404 | No such room | Stops |
| 4408 | Too slow or silent | Reconnects |
| 4429 | Too many connections for this session, room or server | Reconnects |
| Other | Network or restart | Reconnects |

## Several replicas

A socket stays on the replica that accepted it. After a drop, the client reconnects through nginx to any replica; sessions are checked in PostgreSQL, so it does not matter which. There is no resume message: the first snapshot on every connection is the room's full current state, read from the database, so a client cannot be left behind by a notice it missed ([ADR 25](adr/0025-reconcile-from-snapshots.md)). Versions only rise, because every replica reads the same database.

A replica sends a screen each version at most once. When a session ends, any message still waiting for that socket is discarded and nothing more is queued before the close (4401). A co-host who loses a permission but keeps access is sent a reduced view next, and room states already queued for them are discarded first (Phase 5): only a message already being written to the network can still arrive.

## Client rules

1. Connected is not synchronised. Controls unlock when the first snapshot on the new connection has been applied.
2. The first snapshot of a connection is always applied. After that, a lower `version` is ignored.
3. Reconnect after 0.5 s, doubling to 10 s, with random jitter.
4. A buzz is never resent. A host command cut off by a drop is resent once with its original id if the link is back within 10 s; otherwise the host is told to check the screen.
