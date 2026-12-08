# 7. Room-scoped session cookies

**Context.** Nobody should need an account, and the prototype let the browser say who it was.

**Options.** Accounts; signed tokens (JWT) in browser storage; random tokens in `HttpOnly` cookies.

**Decision.** A random token per room and role in a cookie, its hash in the database. The server builds the right view for the role found there.

**Consequences.** Scripts cannot read the token, and revoking is one `UPDATE`. Browsers send the cookie with the WebSocket handshake, so no ticket is needed. Two tabs of one browser are the same player; testing two players needs two browser profiles.

**Reconsider when** accounts arrive or the app and API live on different sites.
