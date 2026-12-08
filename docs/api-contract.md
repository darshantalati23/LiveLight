# REST API

## Live competition configuration

`POST /api/v1/rooms` accepts `participation` (`individual` or `team`), `selfSelectTeams`, `teamNames`, and an ordered `stages` array. Each stage accepts `name`, `mode` (`classic`, `ranked`, `rebound`), `teamPolicy` (`any`, `captain`, `selected`), `questions`, `scoring` (`correct`, `incorrect`, `partial`), `captureMs`, and `qualifyCount`. Requests with top-level `questions` and `scoring` alone create one individual Classic stage.

The room preview advertises participation and entry status. Team selection is an authenticated command after joining. REST snapshots and WebSocket snapshots share the same role-specific shape. The host receives team rosters, stage rules, queues, standings and ledger history. Contestants receive their own team and eligibility. Spectators and projectors receive the current stage and public standings when permitted.

Base path `/api/v1`. JSON. Every `POST` needs an `Origin` header for this site (browsers send it; with `curl` add `-H "Origin: http://localhost:8080"`).

| Method and path | Needs | Does |
|---|---|---|
| `POST /rooms` | Nothing | Creates a room. Returns the code and, once, the recovery key. Sets the host cookie |
| `GET /rooms/{code}` | Nothing | Preview for the join screen. Says whether this browser already joined |
| `POST /rooms/{code}/participants` | Passcode if set | Joins. Sets the player cookie. Joining again from the same browser returns the same player |
| `GET /rooms/{code}/snapshot?role=` | That role | The same view the WebSocket sends |
| `POST /rooms/{code}/host-sessions` | Recovery key | Signs in as host and signs out every earlier host session |
| `POST /rooms/{code}/recovery-key` | Host | Replaces the recovery key |
| `GET /hosted-rooms` | Host cookies | Rooms this browser hosts |
| `GET /actuator/health` (no base path) | Nothing | Health, including the database |

Roles: `host`, `participant`, `display`, `spectator`.

## Create

```json
{ "name": "CS quiz", "capacity": 100, "lateJoin": true, "requireApproval": false,
  "passcode": "", "leaderboard": "live", "spectators": true,
  "questionSeconds": 0, "answerSeconds": 0,
  "questions": 10, "scoring": { "correct": 10, "incorrect": -5, "partial": 5 } }
```

Limits: name 1 to 60 characters, capacity 2 to 500, passcode up to 24, timers 0 to 600 s, questions 1 to 100, points up to 10,000 either way. `leaderboard` is `live`, `between-rounds` or `hidden`.

## Errors

```json
{ "code": "NAME_TAKEN", "detail": null }
```

| Status | Codes |
|---|---|
| 400 | `INVALID` (with the field in `detail`), `NAME_INVALID` |
| 401 | `UNAUTHORIZED` |
| 403 | `BAD_PASSCODE`, `BAD_RECOVERY_KEY`, `BAD_ORIGIN`, `REMOVED`, `SPECTATORS_OFF`, `SUSPENDED` |
| 404 | `NOT_FOUND` |
| 409 | `ROOM_FULL`, `REGISTRATION_CLOSED`, `NAME_TAKEN`, `FINISHED`, and other rule rejections |
| 429 | `RATE_LIMITED` |
| 503 | `SERVICE_UNAVAILABLE` |

The frontend maps codes to sentences in `web/src/domain/messages.ts` and has a fallback for codes it does not know.
