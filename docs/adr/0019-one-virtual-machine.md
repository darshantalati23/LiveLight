# 19. One virtual machine for staging

**Context.** Live events need a process that never sleeps, long WebSocket connections and a database that keeps its data, for as little money as possible.

**Options.** Render, Railway, Koyeb or Fly; Google or AWS free tiers; one VM with Docker Compose.

**Decision.** One VM running the same Compose file plus Caddy for HTTPS. Oracle Cloud Always Free is the suggested VM. See [deployment.md](../deployment.md).

**Consequences.** Local, CI and staging run the same containers and nothing is tied to a provider. Updates mean a few seconds of reconnecting. The machine is a single point of failure, so backups must be copied off it.

**Reconsider when** a real event cannot accept a restart.
