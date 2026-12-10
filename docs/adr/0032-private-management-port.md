# 32. Metrics on a private management port

**Context.** Phase 4 exposed the metrics endpoint in configuration, but the security filter refused every Actuator path except health, so nothing could scrape it (audit P4-001). Opening `/actuator/**` on the application port would put internals one proxy mistake away from the internet.

**Decision.**
- Actuator runs on a second listener, `LIVELIGHT_MANAGEMENT_PORT` (9090). nginx and Caddy only forward to 8080, and Compose never publishes 9090. Prometheus reaches it over a Docker network of its own.
- Only `health` and `prometheus` are exposed.
- The security rule allows the scrape only when the request arrived on the management listener's local port. A request on 8080 for `/actuator/prometheus` is refused even if a proxy were misconfigured to pass it.
- Health stays answered on 8080, status only, for Compose and nginx's `/healthz`.

**Consequences.** One more port per replica, and tests must give each replica its own management port. The hosted check script verifies `/actuator/prometheus` is not served publicly. No credentials are needed for the scrape, because the network is the boundary.

**Reconsider when** Prometheus has to scrape across machines: then the scrape needs TLS and authentication rather than network isolation.
