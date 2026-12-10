#!/usr/bin/env bash
# Phase 3 / 4 / 5 benchmark campaign. Only touches Compose projects named ll5-*, made for this.
# Phase 3 and 4 run from git worktrees in $SCRATCH (phase3 at 9b096fa, phase4 at 5c5d5c3) with their own
# bench overrides ($SCRATCH/phase3-bench.yaml without Redis, $SCRATCH/phase4-bench.yaml = bench/compose.bench.yaml).
set -u
S=${SCRATCH:?set SCRATCH to a working folder}
OUT=$S/bench/campaign
H=$(cd "$(dirname "$0")/../.." && pwd)/measure.mjs
REPO=$(cd "$(dirname "$0")/../../.." && pwd)
mkdir -p $OUT
log() { echo "$(date -u +%FT%TZ) $*" | tee -a $OUT/campaign.log; }
dir_of() { case $1 in p3) echo $S/phase3;; p4) echo $S/phase4;; p5) echo $REPO;; esac; }
files_of() { case $1 in p3) echo "-f compose.yaml -f $S/phase3-bench.yaml";; p4) echo "-f compose.yaml -f $S/phase4-bench.yaml";; p5) echo "-f compose.yaml -f bench/compose.bench.yaml";; esac; }
compose() { (cd "$(dir_of $V)" && COMPOSE_PROJECT_NAME=ll5-$V SERVER_REPLICAS=$N LIVELIGHT_DIAGNOSTICS=true docker compose $(files_of $V) "$@") >> $OUT/compose.log 2>&1; }

start() { # version replicas label
  V=$1 N=$2 RUN=$OUT/$3; mkdir -p $RUN/metrics
  compose down -v; compose up -d --wait --no-build || log "$V up FAILED"
  log "$3 started: $(docker ps --filter label=com.docker.compose.project=ll5-$V --format '{{.Names}}' | sort | tr '\n' ' ')"
  ( while true; do docker stats --no-stream --format "$(date -u +%T),{{.Name}},{{.CPUPerc}},{{.MemUsage}}" $(docker ps -q --filter label=com.docker.compose.project=ll5-$V) >> $RUN/stats.csv 2>/dev/null; sleep 10; done ) &
  STATS=$!
}
stop() { kill $STATS 2>/dev/null; wait $STATS 2>/dev/null; compose down -v; }

bench() { # label env...
  local label=$1; shift; local t0=$(date +%s)
  (cd "$(dir_of $V)" && env COMPOSE_PROJECT_NAME=ll5-$V RAW=$RUN/raw-$label "$@" node $H http://localhost:8000 > $RUN/$label.json 2> $RUN/$label.err)
  local code=$?
  log "$(basename $RUN) $label exit=$code $(( $(date +%s)-t0 ))s"
  if [ $V = p5 ]; then
    for c in $(docker ps --filter label=com.docker.compose.project=ll5-p5 --filter label=com.docker.compose.service=server --format '{{.Names}}'); do
      docker exec $c wget -qO- http://127.0.0.1:9090/actuator/prometheus > $RUN/metrics/$label-$c.txt 2>/dev/null
    done
  fi
}

suite1() {
  bench warmup WORKLOAD=contention PLAYERS=10 QUESTIONS=10
  bench classic WORKLOAD=contention MODE=classic PLAYERS=2,10,25,50,100 QUESTIONS=10
  bench ranked WORKLOAD=contention MODE=ranked PLAYERS=10,50,100 QUESTIONS=10
  bench rebound WORKLOAD=contention MODE=rebound PLAYERS=10,50,100 QUESTIONS=10
  bench independent WORKLOAD=independent ROOMS=6 PLAYERS=10 QUESTIONS=15
  bench payload WORKLOAD=payload ROUNDS=0,10,40,100,200
  bench reports WORKLOAD=reports PLAYERS=50 QUESTIONS=10
  bench idle WORKLOAD=idle SOCKETS=500 HOLD=60
}
suite3() {
  bench warmup WORKLOAD=contention PLAYERS=10 QUESTIONS=10
  bench classic WORKLOAD=contention MODE=classic PLAYERS=10,50,100 QUESTIONS=10
  bench independent WORKLOAD=independent ROOMS=6 PLAYERS=10 QUESTIONS=15
  bench idle WORKLOAD=idle SOCKETS=1000 HOLD=60
  bench recovery WORKLOAD=recovery PLAYERS=60
}

log "campaign begins"
start p4 1 p4-1r-a; suite1; stop
start p5 1 p5-1r-a; suite1; stop
start p3 1 p3-1r-a; suite1; stop
start p5 1 p5-1r-b; suite1; stop
start p4 1 p4-1r-b; suite1; stop
start p4 3 p4-3r; suite3; stop
start p5 3 p5-3r; suite3; stop
start p5 1 p5-sustained; bench warmup WORKLOAD=contention PLAYERS=10 QUESTIONS=10; bench sustained WORKLOAD=sustained ROOMS=4 PLAYERS=25 DURATION=900; stop
start p4 1 p4-sustained; bench warmup WORKLOAD=contention PLAYERS=10 QUESTIONS=10; bench sustained WORKLOAD=sustained ROOMS=4 PLAYERS=25 DURATION=900; stop
log "campaign ends"
