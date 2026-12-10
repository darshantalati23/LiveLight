"""Writes LiveLight's Grafana dashboards into dashboards/*.json.

The JSON files are what Grafana loads, and they are committed. This script is only how they
are kept consistent: one place for units, legends and how latency is aggregated.
Run it after changing a panel:  python deploy/monitoring/grafana/dashboards.py

Latency percentiles are always histogram_quantile() over buckets summed across replicas,
never an average of per-replica percentiles, which would be meaningless.
"""
import json
import pathlib

OUT = pathlib.Path(__file__).parent / "dashboards"
DS = {"type": "prometheus", "uid": "prometheus"}
RATE = "$__rate_interval"


def q(expr, legend="", instant=False, fmt=None):
    target = {"datasource": DS, "expr": expr, "legendFormat": legend, "refId": "ABCDEFGHIJ"[0]}
    if instant:
        target["instant"] = True
        target["range"] = False
    if fmt:
        target["format"] = fmt
    return target


def quantiles(metric, by="", where=""):
    """p50, p95 and p99 of a histogram, buckets summed across every replica first."""
    group = f"le{', ' + by if by else ''}"
    label = f"{{{{{by}}}}} " if by else ""
    return [q(f"histogram_quantile({p}, sum by ({group}) (rate({metric}_bucket{where}[{RATE}])))", f"{label}p{int(p * 100)}")
            for p in (0.5, 0.95, 0.99)]


class Board:
    def __init__(self, uid, title, description):
        self.uid, self.title, self.description = uid, title, description
        self.panels, self.x, self.y, self.row_h = [], 0, 0, 0

    def _place(self, w, h):
        if self.x + w > 24:
            self.x, self.y, self.row_h = 0, self.y + self.row_h, 0
        pos = {"x": self.x, "y": self.y, "w": w, "h": h}
        self.x += w
        self.row_h = max(self.row_h, h)
        return pos

    def _add(self, panel):
        panel["id"] = len(self.panels) + 1
        panel["datasource"] = DS
        self.panels.append(panel)

    def stat(self, title, expr, unit="short", w=4, h=4, steps=None, description=""):
        steps = steps or [("green", None)]
        self._add({
            "type": "stat", "title": title, "description": description, "gridPos": self._place(w, h), "targets": [q(expr, instant=True)],
            "fieldConfig": {"defaults": {"unit": unit, "decimals": None, "noValue": "0",
                                         "thresholds": {"mode": "absolute", "steps": [{"color": c, "value": v} for c, v in steps]}},
                            "overrides": []},
            "options": {"reduceOptions": {"calcs": ["lastNotNull"], "fields": "", "values": False}, "colorMode": "background",
                        "graphMode": "none", "textMode": "value", "justifyMode": "center", "orientation": "auto"},
        })

    def series(self, title, targets, unit="short", w=12, h=8, description="", stack=False, minimum=None):
        defaults = {"unit": unit, "custom": {"lineWidth": 1, "fillOpacity": 10 if not stack else 40, "showPoints": "never",
                                             "spanNulls": False, "stacking": {"mode": "normal" if stack else "none", "group": "A"}}}
        if minimum is not None:
            defaults["min"] = minimum
        for i, t in enumerate(targets):
            t["refId"] = "ABCDEFGHIJ"[i]
        self._add({
            "type": "timeseries", "title": title, "description": description, "gridPos": self._place(w, h), "targets": targets,
            "fieldConfig": {"defaults": defaults, "overrides": []},
            "options": {"legend": {"displayMode": "table", "placement": "bottom", "calcs": ["lastNotNull", "max"]},
                        "tooltip": {"mode": "multi", "sort": "desc"}},
        })

    def table(self, title, expr, w=24, h=6, description=""):
        self._add({
            "type": "table", "title": title, "description": description, "gridPos": self._place(w, h),
            "targets": [q(expr, instant=True, fmt="table")],
            "transformations": [{"id": "organize", "options": {"excludeByName": {"Time": True, "Value": True, "__name__": True}}}],
        })

    def write(self):
        board = {
            "uid": self.uid, "title": self.title, "description": self.description, "tags": ["livelight"], "timezone": "browser",
            "schemaVersion": 41, "version": 1, "editable": False, "graphTooltip": 1, "refresh": "10s",
            "time": {"from": "now-30m", "to": "now"}, "panels": self.panels, "templating": {"list": []}, "annotations": {"list": []},
            "links": [{"title": "LiveLight dashboards", "type": "dashboards", "tags": ["livelight"], "asDropdown": True}],
        }
        (OUT / f"{self.uid}.json").write_text(json.dumps(board, indent=2) + "\n", encoding="utf-8")


def overview():
    b = Board("livelight-overview", "LiveLight · Overview",
              "Is the competition healthy right now? Each number links to a drill-down board. Server-side times only: "
              "the network and the phone are not in them.")
    b.stat("Ready replicas", 'count(up{job="livelight"} == 1)', steps=[("red", None), ("green", 1)],
           description="Replicas whose private metrics port answered the last scrape.")
    b.stat("Replicas configured", "max(livelight_replicas_expected)")
    b.stat("Live connections", "sum(livelight_websocket_connections)", description="Open WebSockets on every replica.")
    b.stat("Commands per second", f"sum(rate(livelight_command_seconds_count[{RATE}]))", unit="ops")
    b.stat("Unexpected errors, 15 min", 'sum(increase(livelight_command_seconds_count{outcome="error"}[15m])) or vector(0)',
           steps=[("green", None), ("red", 1)], description="Failures, not refusals: a late or ineligible press is an ordinary rejection.")
    b.stat("Oldest unannounced change", "max(livelight_outbox_oldest_age_seconds)", unit="s",
           steps=[("green", None), ("orange", 5), ("red", 30)],
           description="How long the oldest committed change has waited to be announced through Redis.")
    b.series("Command time on the server (all replicas)", quantiles("livelight_command_seconds", where='{outcome!="error"}'), unit="s",
             description="From a command reaching a replica to its result: admission, connection, room lock, rules and commit. "
                         "Percentiles from buckets summed over every replica.")
    b.series("Commands by outcome", [q(f"sum by (outcome) (rate(livelight_command_seconds_count[{RATE}]))", "{{outcome}}")], unit="ops", stack=True,
             description="accepted, rejected (expected refusals, such as losing presses), duplicate (a retried id) and error.")
    b.series("Waiting for the room lock and for a connection", [
        q(f"histogram_quantile(0.95, sum by (le) (rate(livelight_room_lock_wait_seconds_bucket[{RATE}])))", "room lock p95"),
        q(f"histogram_quantile(0.99, sum by (le) (rate(livelight_room_lock_wait_seconds_bucket[{RATE}])))", "room lock p99"),
        q(f"sum(rate(hikaricp_connections_acquire_seconds_sum[{RATE}])) / sum(rate(hikaricp_connections_acquire_seconds_count[{RATE}]))",
          "connection acquire, mean")], unit="s",
             description="A contested room serialises on its row lock by design; independent rooms should not wait for each other.")
    b.series("Redis", [q("min(livelight_redis_subscription_healthy)", "replicas hearing Redis (min, 1 = all)"),
                       q(f"histogram_quantile(0.95, sum by (le) (rate(livelight_redis_roundtrip_seconds_bucket[{RATE}])))", "heartbeat round trip p95")],
             description="0 means some replica falls back to reading PostgreSQL every second: still correct, a little slower.")
    b.series("Live connections by replica", [q("sum by (replica) (livelight_websocket_connections)", "{{replica}}")], stack=True)
    b.series("Outbox", [q("max(livelight_outbox_pending)", "waiting"),
                        q(f"histogram_quantile(0.95, sum by (le) (rate(livelight_outbox_lag_seconds_bucket[{RATE}])))", "commit to Redis p95 (s)")],
             description="Changes committed but not yet announced, and how long announcing takes.")
    b.stat("Firing alerts", 'count(ALERTS{alertstate="firing"}) or vector(0)', w=4, h=6, steps=[("green", None), ("red", 1)])
    b.table("Alerts", 'ALERTS{alertstate="firing"}', w=20, h=6, description="Rules in deploy/monitoring/prometheus/alerts.yml.")
    b.write()


def application():
    b = Board("livelight-application", "LiveLight · Application and JVM", "Where command time goes, what the live pipeline sends, and each JVM's resources.")
    b.series("Command time p95 by type", [q(f"histogram_quantile(0.95, sum by (le, type) (rate(livelight_command_seconds_bucket[{RATE}])))", "{{type}}")], unit="s")
    b.series("Commands by type", [q(f"sum by (type) (rate(livelight_command_seconds_count[{RATE}]))", "{{type}}")], unit="ops", stack=True)
    b.series("Expected refusals by reason", [q(f"sum by (code) (rate(livelight_command_rejected_total[{RATE}]))", "{{code}}")], unit="ops", stack=True,
             description="Business rules doing their job: presses after the winner (NOT_ARMED), late presses, rate limits.")
    b.series("Admission and transaction", quantiles("livelight_command_admission_seconds")[1:] + quantiles("livelight_command_transaction_seconds")[1:],
             unit="s", description="Admission: waiting in this replica's per-room queue before taking a connection. Transaction: everything after.")
    b.series("Snapshot read and broadcast", quantiles("livelight_snapshot_load_seconds")[1:] + quantiles("livelight_broadcast_seconds")[1:], unit="s",
             description="Reading one consistent snapshot of a room, then checking sessions, building and queueing every view on this replica.")
    b.series("Message size p95 by audience", [q(f"histogram_quantile(0.95, sum by (le, audience) (rate(livelight_snapshot_bytes_bucket[{RATE}])))", "{{audience}}")],
             unit="bytes", description="One serialised room view. Since Phase 5 it no longer grows with the number of questions played.")
    b.series("Socket writes", quantiles("livelight_websocket_write_seconds")[1:], unit="s")
    b.series("Send queues", [q("sum(livelight_websocket_queue_depth)", "messages waiting, all sockets"),
                             q("max(livelight_websocket_queue_max)", "deepest single queue (limit 64)")],
             description="A deep single queue is one slow client, who is disconnected at 64 and reconnects.")
    b.series("Heap used", [q('sum by (replica) (jvm_memory_used_bytes{area="heap"})', "{{replica}}")], unit="bytes")
    b.series("Live data after GC / maximum", [q("jvm_gc_live_data_size_bytes / jvm_gc_max_data_size_bytes", "{{replica}}")], unit="percentunit", minimum=0)
    b.series("GC pause time per second", [q(f"sum by (replica) (rate(jvm_gc_pause_seconds_sum[{RATE}]))", "{{replica}}")], unit="s")
    b.series("CPU", [q("process_cpu_usage", "{{replica}} process"), q("max(system_cpu_usage)", "machine")], unit="percentunit", minimum=0,
             description="Container memory is not measured from inside the JVM; see docs/observability.md for docker stats.")
    b.series("Threads", [q("jvm_threads_live_threads", "{{replica}} platform"), q("jvm_threads_peak_threads", "{{replica}} peak")],
             description="Platform threads only. Virtual threads, one per socket writer and request, are not counted here.")
    b.write()


def database():
    b = Board("livelight-database", "LiveLight · PostgreSQL", "Connection budget, pool health and contention. PostgreSQL decides every outcome, so this is the hot path.")
    b.stat("Connections in use / maximum", "max(livelight_db_connections) / max(livelight_db_connections_max)", unit="percentunit",
           steps=[("green", None), ("orange", 0.7), ("red", 0.85)], w=6)
    b.stat("Waiting for a lock", "max(livelight_db_sessions_lock_waiting)", w=6, steps=[("green", None), ("orange", 5)])
    b.stat("Oldest open transaction", "max(livelight_db_transaction_oldest_seconds)", unit="s", w=6, steps=[("green", None), ("orange", 5), ("red", 30)])
    b.stat("Pool timeouts, 15 min", "sum(increase(hikaricp_connections_timeout_total[15m])) or vector(0)", w=6, steps=[("green", None), ("red", 1)])
    b.series("Sessions by state (whole database)", [q("max by (state) (livelight_db_sessions)", "{{state}}"),
                                                    q("max(livelight_db_connections_max)", "max_connections")])
    b.series("Each replica's pool", [q("hikaricp_connections_active", "{{replica}} active"), q("hikaricp_connections_idle", "{{replica}} idle"),
                                     q("hikaricp_connections_pending", "{{replica}} waiting")],
             description="See docs/adr/0030: ten per replica by default. Waiting should stay at 0.")
    b.series("Getting a connection", [
        q(f"sum by (replica) (rate(hikaricp_connections_acquire_seconds_sum[{RATE}])) / sum by (replica) (rate(hikaricp_connections_acquire_seconds_count[{RATE}]))", "{{replica}} mean"),
        q("hikaricp_connections_acquire_seconds_max", "{{replica}} max")], unit="s")
    b.series("Holding a connection", [q("hikaricp_connections_usage_seconds_max", "{{replica}} longest")], unit="s")
    b.series("Room lock wait", quantiles("livelight_room_lock_wait_seconds"), unit="s",
             description="SELECT ... FOR UPDATE on the room row. Long only in a contested room, where presses queue by design.")
    b.series("Command transaction", quantiles("livelight_command_transaction_seconds"), unit="s")
    b.write()


def realtime():
    b = Board("livelight-realtime", "LiveLight · Live delivery and recovery",
              "How a committed change reaches every screen: outbox, Redis, reconciliation, sockets, clocks and timers.")
    b.series("Outbox waiting and age", [q("max(livelight_outbox_pending)", "waiting"), q("max(livelight_outbox_oldest_age_seconds)", "oldest (s)")],
             description="Sampled every two seconds by each replica, whatever is scraped.")
    b.series("Commit to Redis", quantiles("livelight_outbox_lag_seconds"), unit="s")
    b.series("Outbox relay", [q(f"sum(rate(livelight_outbox_sent_total[{RATE}]))", "sent"), q(f"sum(rate(livelight_outbox_failures_total[{RATE}]))", "failed"),
                              q(f"sum(rate(livelight_outbox_reclaimed_total[{RATE}]))", "claimed again")], unit="ops",
             description="Claimed again: an earlier claim failed or its lease ran out, as when a replica dies mid-send.")
    b.series("Repairs by reconciliation", [q(f"sum by (replica) (rate(livelight_reconcile_repaired_total[{RATE}]))", "{{replica}}")], unit="ops",
             description="Rooms found newer than their screens by comparing with PostgreSQL: a notice was lost or Redis was down.")
    b.series("Redis per replica", [q("livelight_redis_subscription_healthy", "{{replica}} hearing"),
                                   q("livelight_replicas_heard", "{{replica}} replicas heard")])
    b.series("Redis heartbeat round trip", quantiles("livelight_redis_roundtrip_seconds"), unit="s")
    b.series("Connections opened and closed", [q(f"sum(rate(livelight_websocket_opened_total[{RATE}]))", "opened"),
                                              q(f"sum by (code) (rate(livelight_websocket_closed_total[{RATE}]))", "closed {{code}}")], unit="ops",
             description="Close codes: 1000/1001 normal, 1006 lost, 4401 access ended, 4404 room gone, 4408 too slow or silent, 4429 too many.")
    b.series("Limits counted locally", [q(f"sum by (replica) (rate(livelight_limits_fallback_total[{RATE}]))", "{{replica}}")], unit="ops",
             description="Requests limited by a replica's own share because Redis could not be asked.")
    b.series("Clock offset to the database", [q("livelight_clock_offset_milliseconds", "{{replica}} offset"),
                                              q("livelight_clock_uncertainty_milliseconds", "{{replica}} uncertainty")], unit="ms")
    b.series("Timer expiry delay", quantiles("livelight_timer_expiry_delay_seconds"), unit="s",
             description="From a timer's deadline to the sweep that closed it. The sweep runs every 250 ms.")
    b.series("Access checks retried", [q(f"sum(rate(livelight_access_revalidation_retried_total[{RATE}]))", "retried")], unit="ops")
    b.series("Clock calibration age", [q("livelight_clock_calibration_age_seconds", "{{replica}}")], unit="s")
    b.write()


if __name__ == "__main__":
    OUT.mkdir(exist_ok=True)
    for make in (overview, application, database, realtime):
        make()
    print("wrote", sorted(p.name for p in OUT.glob("*.json")))
