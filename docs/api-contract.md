# REST API

## Live competition configuration

`POST /api/v1/rooms` accepts `participation` (`individual` or `team`), `selfSelectTeams`, `teamNames`, and an ordered `stages` array. Each stage accepts `name`, `mode` (`classic`, `ranked`, `rebound`), `teamPolicy` (`any`, `captain`, `selected`), `questions`, `scoring` (`correct`, `incorrect`, `partial`), `captureMs`, and `qualifyCount`. Requests with top-level `questions` and `scoring` alone create one individual Classic stage.

The room preview advertises participation and entry status. Team selection is an authenticated command after joining. REST snapshots and WebSocket snapshots share the same role-specific shape. The host receives team rosters, stage rules, queues, standings and ledger history. Contestants receive their own team and eligibility. Spectators and projectors receive the current stage and public standings when permitted.

Base path `/api/v1`. JSON. Every `POST`, `PUT` and `DELETE` needs an `Origin` header for this site (browsers send it; with `curl` add `-H "Origin: http://localhost:8080"`).

| Method and path | Needs | Does |
|---|---|---|
| `POST /rooms` | Nothing, or an account if guest rooms are off | Creates a room, owned by the signed-in account if there is one. Returns the code and, once, the recovery key. Sets the host cookie |
| `GET /rooms/{code}` | Nothing | Preview for the join screen. Says whether this browser already joined |
| `POST /rooms/{code}/participants` | Passcode if set | Joins. Sets the player cookie. Joining again from the same browser returns the same player |
| `GET /rooms/{code}/snapshot?role=` | That role | The same view the WebSocket sends |
| `GET /rooms/{code}/setup` | Host, a co-host with `settings`, or the owning account | The setup to create a similar room. No people, scores or passcode |
| `POST /rooms/{code}/owner` | Host and an account | Saves a guest room to the account, once. Signs out other host sessions |
| `POST /rooms/{code}/host-sessions` | Recovery key | Signs in as host and signs out every earlier host session |
| `POST /rooms/{code}/recovery-key` | Host | Replaces the recovery key |
| `GET /hosted-rooms` | Host cookies | Rooms this browser hosts |
| `GET /actuator/health` (no base path) | Nothing | Health, including the database |

Roles: `host`, `cohost`, `participant`, `display`, `spectator`.

## Accounts

| Method and path | Needs | Does |
|---|---|---|
| `GET /account` | Nothing | Who is signed in, and what this site allows |
| `POST /account` | Invitation code, unless registration is open | Registers and signs in |
| `POST /account/admin-setup` | Setup code | Creates the first administrator |
| `POST /account/sign-in`, `/sign-out` | | Signing out also leaves every desk this sign-in opened |
| `POST /account/password` | Current password | Changes it and signs out everywhere else |
| `POST /account/password-reset` | Reset code | Sets a new password |
| `POST /account/admin-session` | Administrator's password | Opens the console for an hour |
| `POST /account/deletion` | Password | Deletes the account and its events |
| `GET`, `POST /account/templates`, `PUT`, `DELETE /account/templates/{id}` | Account | Saved setups, up to 50 |
| `GET /account/rooms` | Account | Own events, with search and paging |
| `POST /account/rooms/{code}/host-session` | Owner | Opens the desk here |
| `DELETE /account/rooms/{code}` | Owner | Deletes an event that is in its lobby or finished |

## Crew

| Method and path | Needs | Does |
|---|---|---|
| `GET`, `POST /rooms/{code}/cohosts` | Host | Lists, or invites. The code is returned once |
| `POST /rooms/{code}/cohosts/{id}/invitation` | Host | A new code. The old one, and any session it made, stop working |
| `PUT`, `DELETE /rooms/{code}/cohosts/{id}` | Host | Changes permissions, or removes |
| `POST /rooms/{code}/cohost-sessions` | Invitation code | Becomes the co-host in this browser |

## Reports

All need the host, a co-host with `history`, or the owning account.

| Path | Returns |
|---|---|
| `GET /rooms/{code}/report` | Totals, standings, people, stages, and the first 5,000 ledger lines and answers. Every total counts every row; `truncated: true` says the two lists stop early |
| `GET /rooms/{code}/timeline?from=` | 100 lines of history |
| `GET /rooms/{code}/timeline/{seq}` | Presses and standings at that line. `partial: true` when team membership at that moment is partly today's (team changes recorded before schema version 5) |
| `GET /rooms/{code}/export/{file}` | `standings.csv`, `stages.csv`, `roster.csv`, `answers.csv`, `scores.csv`, `report.json`, `history.json`. Always complete, however large the event: written as it is read, from one consistent read, within two minutes |

`GET /rooms/{code}/scores?before={seq}&limit={n}` returns the score ledger newest first: `{ "scores": [...], "next": seq or null, "total": n }`, at most 100 a page. Pass `next` as `before` for the following page; new entries never shift a page. It needs the host, the owning account, or a co-host who may see scores (`adjudicate`, `award`, `correct` or `history`).

Standings in reports, downloads, replay and live screens come from one function. A completed stage lists the contestants frozen when it completed; names are always today's.

## Administration

All need an administrator who entered their password within the hour. Otherwise the answer is 401, or 403 with `CONFIRM_PASSWORD`.

| Method and path | Does |
|---|---|
| `GET /admin/overview`, `/rooms`, `/audit`, `/limits` | Status, rooms, audit history, limits reached. The overview lists every replica heard in the last 15 s with its own socket count, and whether this replica hears Redis. `/limits` shows refusals by the replica that answered |
| `GET /admin/rooms/{code}/names` | Player names in one room. Writes an audit entry |
| `POST /admin/rooms/{code}/suspension` | Suspends or restores, with a reason |
| `GET`, `PUT /admin/settings` | Platform settings |
| `POST /admin/invitations`, `/password-resets`, `/account-state` | Invites, resets, disables or enables |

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
| 401 | `UNAUTHORIZED`, `SIGNED_OUT`, `BAD_LOGIN` |
| 403 | `BAD_PASSCODE`, `BAD_RECOVERY_KEY`, `BAD_ORIGIN`, `REMOVED`, `SPECTATORS_OFF`, `SUSPENDED`, `FORBIDDEN`, `CONFIRM_PASSWORD`, `BAD_CODE`, `BAD_INVITATION`, `ACCOUNTS_CLOSED`, `GUESTS_OFF` |
| 404 | `NOT_FOUND` |
| 409 | `ROOM_FULL`, `REGISTRATION_CLOSED`, `NAME_TAKEN`, `FINISHED`, and other rule rejections |
| 413 | Body over 64 KB |
| 429 | `RATE_LIMITED`, with `Retry-After` |
| 503 | `SERVICE_UNAVAILABLE` |

The frontend maps codes to sentences in `web/src/domain/messages.ts` and has a fallback for codes it does not know.
