# Security model

## Credentials

| Secret | Made of | Stored as | Lifetime |
|---|---|---|---|
| Session token | 256 random bits, in a cookie | SHA-256 | Host 30 days, player 7 days; revocable |
| Recovery key | 16 random characters (about 74 bits) | bcrypt | Until replaced or the room expires |
| Room passcode | Chosen by the host | bcrypt | The room's life |

A room code only finds a room. It never grants host rights.

Cookies are `HttpOnly`, `SameSite=Strict`, limited to `/api`, and `Secure` unless `LIVELIGHT_SECURE_COOKIES=false` (needed for phones on plain-HTTP Wi-Fi). There is one cookie per room and role, so a browser can host one room and play in another.

The recovery key and passcode reach the host's page once, at creation, and are kept in memory only.

## Deciding who is asking

The server looks up the cookie's token and gets the room, role and player. Nothing in a message is proof of identity. The session is checked again inside each command's transaction, so signing out a host takes effect at once. `CommandGateway` lists which commands each role may send.

## Cross-site requests

State-changing requests and WebSocket handshakes must carry an `Origin` that matches the request's `Host` or `LIVELIGHT_ALLOWED_ORIGINS`. Together with `SameSite=Strict` this replaces CSRF tokens. A missing `Origin` is refused.

## What each role receives

Views are separate Java records; database rows are never serialised.

| | Host | Player | Screen and spectator |
|---|---|---|---|
| Other people | All, with status | Only who is answering | Approved players' names |
| Scores, when hidden | Yes | Not sent, nor are points | Not sent, nor are points |
| Score history and log | Yes | No | No |
| Passcode, recovery key, tokens | No | No | No |

Players who are awaiting approval or removed get no game data. If the host turns spectators off, the big screen opens only in a browser that is also hosting the room.

## Abuse limits

Per address: 30 wrong passcodes and 10 wrong recovery keys a minute for each room, 30 new rooms a minute. Per connection: 40 commands in 10 seconds. Counters are in memory.

## Known gaps

- Anyone with the code can join several times from different browsers. Use a passcode, approval or the entry lock.
- A removed player can come back from another browser.
- If the reply to a join is lost, the name is taken and the player must use another; the host can remove the ghost.
- Anyone with the code can see the public view while spectators are on, even if the room has a passcode.
- Joining, previews, snapshots and open sockets have no limit per address, because a hall full of phones often shares one. Someone determined can fill a room or slow the server down. Put a rate-limiting proxy in front before opening this to the internet.
- Because a hall shares one address, one person there can use up the recovery attempts for a minute at a time.
- A short passcode can be guessed from many addresses. It keeps out passers-by, not attackers.
- While scores are hidden, everyone still sees whether each answer was right, as the room does. Someone keeping count can estimate the scores.
- Names that only look alike, such as Cyrillic and Latin letters, count as different.
- `LIVELIGHT_BEHIND_PROXY=true` is unsafe if the server's own port can be reached directly.
- No platform administrator exists. The admin screens are demonstration-only.
- No external security review has been done.
