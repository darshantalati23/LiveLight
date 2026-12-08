# 14. Co-host invitations are single use

**Context.** A link is the easiest thing to send, and links leak through history, logs and screenshots.

**Options.** A permanent link per co-host; email invitations; a one-time link exchanged for a cookie.

**Decision.** 256 random bits in the URL fragment, which browsers never send to a server. The page removes it from the address bar and exchanges it for a room-scoped cookie. Only its hash is stored. It works once, within 24 hours.

**Consequences.** A forwarded link fails once used, and the host can see whether it was accepted. A co-host on a new device needs a new link, which also ends their old session.

**Reconsider when** LiveLight can send email.
