# 6. Raw WebSocket, not STOMP

**Context.** Clients need commands, acknowledgements and a view cut down for their role.

**Options.** STOMP with Spring's broker; Socket.IO; raw WebSocket with our own JSON.

**Decision.** Raw WebSocket and the small [protocol](../ws-protocol.md).

**Consequences.** Each connection gets its own payload, so there is no shared topic that could leak scores. We wrote heartbeats, reconnection and back-pressure ourselves, and test them.

**Reconsider when** we need many independent subscriptions per client.
