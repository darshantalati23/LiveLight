# WebSocket protocol, version 1

`/api/v1/rooms/{code}/live?role=host|participant|display|spectator`

Raw WebSocket, one JSON object per text message, 8 KB at most from a client. The session cookie is sent with the handshake; a wrong `Origin` is refused with 403.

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
  "version": 42, "serverTime": 1765180000100, "causedBy": "9f0c…", "payload": { } }
```

`version` rises by one with each committed change. Several quick changes may arrive as one snapshot. The payload is the host, player or public view.

**Heartbeat** every 10 s: `{ "v": 1, "kind": "heartbeat", "serverTime": … }`. The server also sends protocol pings and drops a connection silent for 35 s.

**Error** for a message that cannot be read as a command: `{ "v": 1, "kind": "error", "code": "MALFORMED", "detail": "…" }`.

## Close codes

| Code | Meaning | Client |
|---|---|---|
| 4401 | No valid session for this role | Stops; offers joining or recovery |
| 4403 | Spectating is off | Stops |
| 4404 | No such room | Stops |
| 4408 | Too slow or silent | Reconnects |
| Other | Network or restart | Reconnects |

## Client rules

1. Connected is not synchronised. Controls unlock when the first snapshot on the new connection has been applied.
2. The first snapshot of a connection is always applied. After that, a lower `version` is ignored.
3. Reconnect after 0.5 s, doubling to 10 s, with random jitter.
4. A buzz is never resent. A host command cut off by a drop is resent once with its original id if the link is back within 10 s; otherwise the host is told to check the screen.
