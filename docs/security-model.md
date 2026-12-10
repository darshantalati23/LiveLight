# Security model

## Credentials

| Secret | Made of | Stored as | Lifetime |
|---|---|---|---|
| Session token | 256 random bits, in a cookie | SHA-256 | Host 30 days, player 7 days; revocable |
| Recovery key | 16 random characters (about 74 bits) | bcrypt | Until replaced or the room expires |
| Room passcode | Chosen by the host | bcrypt, at a low cost so that a hall can join quickly | The room's life |
| Account password | Chosen by its owner | bcrypt | Until changed |
| Account session | 256 random bits, in a cookie | SHA-256 | 14 days; administration 1 hour after entering the password again |
| Co-host invitation, account invitation, reset code | 256 random bits, after the `#` of a link | SHA-256 | One use. 24 hours for co-hosts, 7 days for accounts |
| Administrator setup code | Chosen at deployment, 20 characters or more | Environment only | Until the first administrator exists |

A room code only finds a room. It never grants host rights.

Cookies are `HttpOnly`, `SameSite=Strict`, limited to `/api`, and `Secure` unless `LIVELIGHT_SECURE_COOKIES=false` (needed for phones on plain-HTTP Wi-Fi). There is one cookie per room and role, so a browser can host one room and play in another.

Browsers never send the part of a link after `#`, so invitation and reset codes stay out of server logs.

The recovery key and passcode reach the host's page once, at creation, and are kept in memory only.

## Deciding who is asking

The server looks up the cookie's token and gets the room, role and player. Nothing in a message is proof of identity. The session is checked again inside each command's transaction, so signing out a host or removing a co-host takes effect at once, even for a command already on its way. `CommandGateway` lists which permission each command needs.

Sign-in gives the same answer, after the same work, for a wrong password and an unknown email. In an owned room the account has the last word: opening it signs out any host who got in with a stolen recovery key.

An administrator has no way into a room's desk. Looking up player names in a room is written to the audit history, as are suspensions, settings, account actions, crew changes and score corrections.

## Cross-site requests

State-changing requests and WebSocket handshakes must carry an `Origin` that matches the request's `Host` or `LIVELIGHT_ALLOWED_ORIGINS`. Together with `SameSite=Strict` this replaces CSRF tokens. A missing `Origin` is refused.

## What each role receives

Views are separate Java records; database rows are never serialised.

| | Host, and co-hosts as permitted | Player | Screen and spectator |
|---|---|---|---|
| Other people | All, with status | Only who is answering | Approved players' names |
| Scores, when hidden | Yes | Not sent, nor are points | Not sent, nor are points |
| Score history and log | Yes | No | No |
| Passcode, recovery key, tokens | No | No | No |

Players who are awaiting approval or removed get no game data. If the host turns spectators off, the big screen opens only in a browser that is also hosting the room.

Host sessions authorize team assignment, role changes, stage rules, advancement and ledger writes. Participant team selection uses the session's participant ID and requires the room's self-selection setting and an unlocked lobby membership. Contestant, participant, stage and team lookups include the room. Host audit identifiers are independent UUIDs, separate from cookie tokens and token hashes.

Host projections include full queue, qualification results for the desk, scoring rules and ledger. Public views and participant views omit those records. A participant receives their own Ranked position and eligibility reason. When scores are hidden, projections withhold standings, stage standings and award values across all scenes. **Hide scores** continues to apply at the finish. The **Not until the end** visibility option reveals scores at the finish when the explicit hide flag is clear.

The command envelope allows 24 KiB for up to 500 contestant UUIDs in a bulk operation. Team count is bounded by room capacity, stage definitions by 20, and capture windows by 100–5,000 ms. Lobby team changes, capture expiry, role changes and scoring share the room's transaction lock.

## Abuse limits

A hall full of phones often shares one address, so limits per address are generous and the strict ones count per room, account or session.

| Action, per minute | Limit |
|---|---|
| New rooms | 30 per address, 300 in all |
| Unknown room codes | 300 per address |
| Joining | 600 per room |
| Wrong passcodes | 100 per address and room, counted only when wrong; 300 tries per room, counted first |
| Wrong recovery keys | 10 per address and room, 60 per room |
| Sign-in | 10 per address and email, 100 per email, 60 per address |
| Registering, resets | 20 per address |
| Password again, when signed in | 10 per account |
| Administrator setup | 20 per address |
| Accepting invitations | 30 per address |
| Opening live screens | 5,000 per address |
| Reports and downloads | 30 each per organiser, three at a time in all |
| Replay moments | 300 per organiser |

Also 40 commands in 10 seconds per connection; 10 connections per session, 300 public ones per room, 5,000 in all with the last 1,000 kept for players; 64 KB per request and 24 KB per message.

**With several replicas** ([ADR 29](adr/0029-shared-rate-limits.md)):

| Limit | Counted |
|---|---|
| Every limit in the table above | Across all replicas, in Redis. Each key expires after two minutes |
| The same, while Redis is unreachable | By each replica alone, at its share of the limit (`LIVELIGHT_REPLICAS`), rounded down and at least one |
| Public screens per room | Across replicas, from presence; approximate |
| Commands per connection, connections per session, 5,000 sockets | Per replica: they protect that process |
| Reports at once | Three per replica |
| Room capacity, running rooms, co-hosts | Exactly, in PostgreSQL |

Each replica's local fallback has a size limit; when it is reached, newcomers share one count per action. An IPv6 network (/64) counts as one address. nginx adds 100 API calls a second per address, with bursts of 3,000.

## Several replicas

- Redis carries room ids, versions, replica names, random socket ids, participant ids and limit keys. Never a token, a password or any room content.
- Limit keys hold a SHA-256 hash of the address or email they count, for two minutes. That keeps them out of plain sight but is not secret: an IPv4 address can be found by hashing every possible one. Redis is reachable only on Docker's private network.
- Anyone able to publish to Redis could make replicas read the database more, or fake a heartbeat. They could not grant access or change a view: notices only make replicas read PostgreSQL.
- A replica never takes a privilege from Redis.
- Ending access writes an outbox note in the same transaction. Each replica checks its sockets in that room when the note arrives, before every broadcast, and every 30 seconds whatever happens. A revoked socket's waiting messages are discarded and nothing new is queued ([ADR 27](adr/0027-revocation-across-replicas.md)). If the immediate check on the committing replica fails, it is retried, and the person who ended the access is not told that their committed change failed (P4-004).
- A co-host whose permissions are reduced keeps their session, so their socket stays open. Room states already waiting in its queue were made for the old permissions; they are discarded before the reduced view is queued. The one message that may already be on the network cannot be recalled.
- Redis has no password in Compose because it is reachable only on Docker's private network; in hosted staging it is on the internal network with the database.

## Metrics and monitoring (Phase 5)

- Actuator runs on a separate management listener (`LIVELIGHT_MANAGEMENT_PORT`, 9090) that nginx and Caddy never forward to and Compose never publishes. Only `health` and `prometheus` exist; there is no `env`, `configprops`, `heapdump`, `loggers` or `shutdown`. The scrape is allowed only for a request that arrived on that listener, so it stays refused on the application port even if a proxy were misconfigured to forward `/actuator/` (`deploy/check.sh` checks it).
- Metrics carry no room code, name, participant, account, command or event id: only command types, roles, outcomes, close codes, rejection codes and the replica's name.
- Inside Docker, the management port is reachable from the containers on the replicas' networks: nginx and Caddy on the default network, Prometheus and Grafana on the monitoring one. None of them forwards it, and none of the database, Redis or the outside world can reach it. Metrics hold no secrets, only counts and timings.
- Prometheus and Grafana run only with `--profile monitoring`, on a network of their own shared with the replicas, and publish their ports on 127.0.0.1 only. Grafana has no user accounts at all, so there is no default password: it shows the provisioned dashboards read-only. Hosted, reach them through an SSH tunnel.
- Logs name the replica, and while a command runs its room id and command id. Never a payload, token or typed name.

## Drafts in the browser

The create page keeps an unfinished form in `sessionStorage` (this tab only), without the room passcode: it stays in the form's memory and is gone after a reload. A draft stored by an earlier version is cleaned as soon as it is read, and creating the room removes the draft (IND-08).

## In the browser

nginx sends a Content-Security-Policy that allows only LiveLight's own files, and forbids framing. Caddy adds HSTS when hosted. Downloads prefix cells that a spreadsheet would run as a formula.

## Privacy and retention

| Kept | For |
|---|---|
| Player names, teams, presses, judgements | As long as their room |
| Guest rooms | 30 days after the last change |
| Saved rooms | 180 days after the last change, or until the owner deletes them |
| Email, name, password hash | Until the account is deleted. Deleting it deletes its rooms |
| Audit history: names, room codes, actions | 1 year |
| Addresses | As a SHA-256 hash, in Redis for two minutes, for limits. In nginx logs until they rotate at 50 MB |
| Backups | 14 days on the machine, so deleted data can last that much longer |

No tracking, advertising or email. The same facts are shown to visitors at `/privacy`.

## Known gaps

- Anyone with the code can join several times from different browsers. Use a passcode, approval or the entry lock.
- A removed player can come back from another browser.
- If the reply to a join is lost, the name is taken and the player must use another; the host can remove the ghost.
- Anyone with the code can see the public view while spectators are on, even if the room has a passcode.
- The limits stop accidents and simple abuse, not a distributed attack.
- While Redis is down, each replica counts limits on its own share, so the limits are stricter, not looser, until it returns. If Redis comes and goes within one minute, up to twice a limit can pass in that minute.
- Projectors and spectator screens have no session, so they are not closed when an organiser's access ends or spectators are switched off. They only ever see the public view.
- Presence can say someone is connected for up to 20 seconds after their replica died, or after they left while Redis was unreachable. It decides nothing.
- People who share an address, or who know an organiser's email, can use up some tries for a minute at a time. Anyone already signed in is unaffected.
- Emails are not verified and there is no second factor. Whoever runs the site hands out invitations and resets, and must be sure who is asking.
- Registration says when an email is already in use. With invitations on, only an invited person can see that.
- Strangers can fill a room's 300 public places. A big screen opened in an organiser's own browser always gets in.
- A co-host invitation works for whoever opens it first. Check the name in the crew list.
- Backups are not encrypted.
- A short passcode can be guessed from many addresses. It keeps out passers-by, not attackers.
- While scores are hidden, everyone still sees whether each answer was right, as the room does. Someone keeping count can estimate the scores.
- Names that only look alike, such as Cyrillic and Latin letters, count as different.
- `LIVELIGHT_BEHIND_PROXY=true` is unsafe if the server's own port can be reached directly.
- No external security review has been done.
