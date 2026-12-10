# Observability

How to see what LiveLight is doing, and how to find out why a room is slow or a replica failed. Phase 5. For what the numbers were in our own measurements, see [performance-results.md](performance-results.md).

## What runs where

```mermaid
flowchart LR
  subgraph public[Reached by visitors]
    N[nginx :80] -->|/api, /healthz| A1[replica :8080]
    N --> A2[replica :8080]
  end
  subgraph private[monitoring network, loopback ports only]
    P[Prometheus :9091 on 127.0.0.1] -->|/actuator/prometheus every 5 s| M1[replica :9090]
    P --> M2[replica :9090]
    G[Grafana :3000 on 127.0.0.1] --> P
  end
```

- Each replica serves its application on port 8080 and Actuator on a **separate management listener**, port 9090 (`LIVELIGHT_MANAGEMENT_PORT`). nginx and Caddy only forward to 8080. Compose never publishes 9090.
- Only two Actuator endpoints exist: `health` and `prometheus`. The scrape is allowed only for a request that arrived on the management listener (`ManagementPort`, `SecurityConfig`). On 8080, `/actuator/prometheus` answers 403 even if someone maps it there by mistake. `/actuator/health` is answered on 8080 with `{"status":"UP"}` only, for the Compose health check and nginx's `/healthz`.
- Prometheus finds every replica through Docker's DNS: the name `server` resolves to one address per running replica. It is looked up again every 5 seconds, so a replica that is added, restarted or replaced is scraped at its new address.
- Grafana shows the provisioned dashboards to anyone on this machine without signing in, as a read-only viewer. No account exists at all (`GF_SECURITY_DISABLE_INITIAL_ADMIN_CREATION`), so there is no default password to leak. Dashboards are files in the repository; edits in Grafana are not kept.

Monitoring is optional. An ordinary `docker compose up` starts neither Prometheus nor Grafana.

## Starting it

```powershell
docker compose --profile monitoring up --build --wait
```

With three replicas:

```powershell
$env:SERVER_REPLICAS = 3; docker compose --profile monitoring up --build --wait
```

On Linux or macOS: `SERVER_REPLICAS=3 docker compose --profile monitoring up --build --wait`.

- Grafana: <http://127.0.0.1:3000> opens on **LiveLight · Overview**.
- Prometheus: <http://127.0.0.1:9091>, with alerts under Status → Rules and Alerts.
- `PROMETHEUS_PORT`, `GRAFANA_PORT` and `PROMETHEUS_RETENTION` (default `3d`, and at most 1 GB) change the defaults.
- Stop and remove everything with `docker compose --profile monitoring down`. Add `-v` only if you also want to delete the database and the metrics history.

On the hosted setup the same profile listens on the server's loopback only. Reach it through an SSH tunnel (`ssh -L 3000:127.0.0.1:3000 host`), never by opening a port.

To scrape one replica by hand from inside the network:

```powershell
docker compose exec server wget -qO- http://127.0.0.1:9090/actuator/prometheus | Select-String livelight_command
```

## Metrics

Every LiveLight metric has a `replica` label (the container's name) and nothing finer. There is never a label with a room code, participant, account, command or event id. Those would make a new time series for every room and person.

Latency timers share one set of buckets (1 ms to 10 s, `shared/Metrics`). Percentiles across replicas are always `histogram_quantile()` over **buckets summed first**, for example:

```promql
histogram_quantile(0.95, sum by (le) (rate(livelight_command_seconds_bucket[1m])))
```

Averaging each replica's own p95 would be meaningless, so the dashboards never do it.

### Commands

| Metric | Meaning |
|---|---|
| `livelight_command_seconds{type, role, outcome}` | Server time from a command reaching the replica to its result: admission, connection, room lock, rules, commit. `outcome` is `accepted`, `rejected` (an expected refusal, such as a losing press), `duplicate` (a retried id) or `error` (unexpected). |
| `livelight_command_admission_seconds` | Waiting in the replica's per-room queue before taking a database connection. |
| `livelight_room_lock_wait_seconds` | Waiting for the room row lock (`SELECT … FOR UPDATE`). Long only in a contested room, where presses queue by design. |
| `livelight_command_transaction_seconds` | Connection, lock, rules and commit. |
| `livelight_command_rejected_total{code}` | Expected refusals by reason. |
| `livelight_command_errors_total` | Unexpected failures. The same commands as `outcome="error"`, in a counter that exists from start-up, so an alert sees the first one. |
| `livelight_timer_expiry_delay_seconds` | From a timer's deadline to the sweep that expired it (the sweep runs every 250 ms). |

None of these is what a player experiences. The network both ways, the phone's own work and the rendering are added on top; only the client can measure that (`bench/measure.mjs` does).

### Live delivery

| Metric | Meaning |
|---|---|
| `livelight_outbox_pending`, `livelight_outbox_oldest_age_seconds` | Notes committed but not yet handed to Redis, and the oldest one's age. Sampled together every 2 s by each replica, whatever is scraped (P4-003). |
| `livelight_outbox_lag_seconds` | From the commit that wrote a note to Redis accepting it. |
| `livelight_outbox_sent_total`, `_failures_total`, `_reclaimed_total` | Notes sent, failed sends, and notes claimed again because an earlier claim failed or its lease ran out. |
| `livelight_snapshot_load_seconds` | Reading one consistent snapshot of a room. |
| `livelight_broadcast_seconds` | Reading, checking sessions, building and queueing one room's views on this replica. |
| `livelight_snapshot_bytes{audience}` | Size of one serialised view: `host`, `cohost`, `participant`, `display`, `spectator`. |
| `livelight_websocket_connections`, `_opened_total`, `_closed_total{code}` | Open sockets, accepted connections (reconnections included), closures by close code. Only LiveLight's own codes and the standard ones are labels; a code a client invents counts as `other`. |
| `livelight_websocket_queue_depth`, `_queue_max` | Messages waiting in every socket's send queue, and the deepest single queue (dropped at 64). |
| `livelight_websocket_write_seconds` | Writing one message to a socket. |
| `livelight_reconcile_repaired_total` | Rooms found newer than their screens by comparing with PostgreSQL: a lost notice, or Redis down. |
| `livelight_access_revalidation_retried_total` | Socket checks after an access change that failed and were retried (P4-004). |

### Redis, clocks and replicas

| Metric | Meaning |
|---|---|
| `livelight_redis_subscription_healthy` | 1 while the replica hears its own heartbeat through Redis. |
| `livelight_redis_roundtrip_seconds` | From publishing the heartbeat to hearing it back. |
| `livelight_replicas_heard`, `livelight_replicas_expected` | Replicas heard through Redis recently (itself included), and `LIVELIGHT_REPLICAS`. |
| `livelight_limits_fallback_total` | Requests limited by the replica's own share because Redis could not be asked. |
| `livelight_clock_offset_milliseconds`, `_uncertainty_milliseconds`, `livelight_clock_calibration_age_seconds` | This replica's clock against PostgreSQL's, and how recently that was measured. |

### Database and resources

| Metric | Meaning |
|---|---|
| `hikaricp_connections_{active,idle,pending,max}` | Each replica's pool. `pending` above 0 means requests wait for a connection. |
| `hikaricp_connections_acquire_seconds`, `_usage_seconds`, `_timeout_total` | Getting a connection, holding one, and giving up after 5 s. |
| `livelight_db_connections`, `livelight_db_connections_max` | Every client connection to PostgreSQL, against `max_connections`. Same value on every replica: take the max. |
| `livelight_db_sessions{state}`, `livelight_db_sessions_lock_waiting`, `livelight_db_transaction_oldest_seconds` | From `pg_stat_activity`, sampled every 10 s. |
| `livelight_maintenance` | 1 while an administrator has the platform in maintenance; alerts stay quiet. |
| `jvm_*`, `process_cpu_usage`, `system_cpu_usage` | Heap, garbage collection, platform threads and CPU, from Micrometer. |

Not measured from inside the JVM: container memory and virtual threads. Use `docker stats` for the first.

We did not add postgres_exporter or redis_exporter. Everything the dashboards and alerts need is read by the application itself in one cheap query every 10 seconds. An exporter would add a container and a credential for numbers nobody here acts on.

## Dashboards

| Dashboard | For |
|---|---|
| **Overview** | Is the competition healthy now? Ready replicas, live connections, commands per second, unexpected errors, the oldest unannounced change, command time p50/p95/p99, outcomes, lock and connection waits, Redis, firing alerts. |
| **Application and JVM** | Where command time goes, by type; expected refusals; admission and transaction; snapshot read, broadcast, message sizes; socket writes and queues; heap, GC, CPU, threads. |
| **PostgreSQL** | Connections against the maximum, lock waiters, the oldest transaction, each replica's pool, connection acquisition, room lock wait. |
| **Live delivery and recovery** | Outbox age and lag, the relay, reconciliation repairs, Redis per replica, connections opened and closed by code, local limits, clocks, timer delay. |

They are generated from `deploy/monitoring/grafana/dashboards.py`. Change that file and run it, rather than editing JSON or editing in Grafana.

## Alerts

Prometheus evaluates [alerts.yml](../deploy/monitoring/prometheus/alerts.yml) every 5 seconds. Firing alerts appear in Prometheus and on the Overview dashboard. No notifications are sent anywhere: in this project somebody watching the dashboard is the incident process. While the platform is in maintenance, the alerts a planned restart would set off stay quiet (replicas, outbox, Redis, command errors, connection waits); "no replica" and the capacity alerts still fire.

| Alert | Fires when | First look |
|---|---|---|
| LiveLightNoReplica | no replica answers its scrape for 30 s | `docker compose ps`; the site is down |
| LiveLightReplicaMissing | a replica hears fewer replicas than configured for 30 s | which replica's count is low; is one container gone or cut off from Redis |
| LiveLightOutboxBehind | a change has waited over 5 s to be announced, for 15 s | Redis panel; `livelight_outbox_failures_total` |
| LiveLightOutboxStuck | over 30 s, for 30 s | Redis down or every relay failing; screens still catch up by polling every second |
| LiveLightCommandErrors | any unexpected command error in the last 5 minutes | replica logs for `Command … failed` |
| LiveLightDatabaseWaits | requests queue for a pooled connection, or any time out | PostgreSQL dashboard; a long transaction or too many replicas for the budget |
| LiveLightDatabaseNearlyFull | over 85% of `max_connections` for a minute | the connection budget, docs/adr/0030 |
| LiveLightRedisDegraded | a replica cannot hear Redis for 20 s | Redis container; correctness is unaffected |
| LiveLightMemoryPressure | heap over 85% full after collections for 5 minutes | connections and queue depth on that replica |
| LiveLightSlowClients | a socket's send queue above 48 for a minute | usually one poor network; many at once means the server |

The thresholds come from our measurements: in normal play the outbox empties in well under a second and nothing queues for connections, so 5 s and any pending connection are already unusual. CI checks the rules with `promtool test rules` against `alerts.test.yml`, which also shows each alert firing and staying quiet in maintenance.

## Logs

Each log line names its replica. A line written while a command runs also names its room and command id (`room=… cmd=…`), so one press can be followed through every replica:

```
 WARN [7f3c2a91b0de] room=0b8f6c1e-… cmd=4f2d…: Could not send room 0b8f6c1e-… version 812 to Redis: …
```

No line contains a payload, a credential or a name typed by a player. For JSON logs, set `LOGGING_STRUCTURED_FORMAT_CONSOLE=logstash` on the server (a Spring Boot property); the same keys appear as fields.

## Runbook

### A buzz felt slow

Follow one press from the phone to every screen:

1. **Client.** Did the phone show "Updates may lag"? That means its replica cannot hear Redis; the state still arrives by polling about a second later. Use the bench harness's propagation figures for what is normal on your machine.
2. **Admission and lock.** Overview → *Waiting for the room lock*. In a room where 100 people press at once, each waits behind the others by design: the lock serialises one room's commands so the database decides one winner. A high `livelight_command_admission_seconds` with a low lock wait means the replica is short of connections, not the room.
3. **Connection.** PostgreSQL → *Getting a connection*. Waiting here means the pool is exhausted: look for a long transaction (*Oldest open transaction*) or reports running alongside play.
4. **Commit to announcement.** Live delivery → *Commit to Redis*. Above a few milliseconds means Redis is slow or down.
5. **Snapshot and send.** Application → *Snapshot read and broadcast*, then *Socket writes* and *Send queues*. One deep queue is one slow phone; it is disconnected at 64 queued messages and reconnects.
6. **Logs.** Search every replica's log for the command id the phone sent (`cmd=…`).

### A replica died

`LiveLightReplicaMissing` fires within about 30 s, and the dead replica's targets drop off the Overview. Its phones reconnect to the others through nginx (measured: [performance-results.md](performance-results.md)). Notes it committed but never sent are claimed by another replica's relay when their lease runs out (10 s), so `livelight_outbox_reclaimed_total` rises. Start a replacement with `docker compose up -d --wait`; Prometheus finds it within 5 s.

### Redis is down or hanging

`LiveLightRedisDegraded`. Screens show that updates may lag and catch up from PostgreSQL every second. Limits fall back to each replica's share (`livelight_limits_fallback_total`). The outbox grows and alerts at 5 s and 30 s. Nothing is decided by Redis, so nothing has to be repaired: when Redis returns, the outbox drains and every room is resent.

### PostgreSQL is saturated

`LiveLightDatabaseWaits` or `NearlyFull`. Every replica's pool together must stay well under `max_connections` (docs/adr/0030). Do not raise the pool size first: look for a long transaction, an expensive report, or a replica added without lowering `LIVELIGHT_DB_POOL`.
