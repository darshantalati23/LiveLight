# 5. What goes over REST and what over WebSocket

**Context.** Joining sets a cookie and needs clear errors. Playing needs speed and push.

**Options.** Everything over WebSocket; REST with polling; a split.

**Decision.** REST for getting in: create, preview, join, recover. WebSocket for everything inside a room.

**Consequences.** Cookies are set by normal HTTP responses. Live commands have one path.

**Reconsider when** another program needs to run a room without a socket.
