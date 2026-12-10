#!/usr/bin/env bash
set -u
S=${SCRATCH:?set SCRATCH to a working folder}
H=$(cd "$(dirname "$0")/../.." && pwd)/measure.mjs
OUT=$S/bench/reps; mkdir -p $OUT
dir_of() { case $1 in p4) echo $S/phase4;; p5) echo $(cd "$(dirname "$0")/../../.." && pwd);; esac; }
files_of() { case $1 in p4) echo "-f compose.yaml -f $S/phase4-bench.yaml";; p5) echo "-f compose.yaml -f bench/compose.bench.yaml";; esac; }
block() { # version
  V=$1
  (cd "$(dir_of $V)" && COMPOSE_PROJECT_NAME=ll5-$V SERVER_REPLICAS=1 docker compose $(files_of $V) down -v >/dev/null 2>&1; COMPOSE_PROJECT_NAME=ll5-$V SERVER_REPLICAS=1 docker compose $(files_of $V) up -d --wait --no-build >/dev/null 2>&1)
  (cd "$(dir_of $V)" && WORKLOAD=contention PLAYERS=10 QUESTIONS=10 node $H http://localhost:8000 >/dev/null 2>&1)
  for i in 1 2 3 4 5; do
    (cd "$(dir_of $V)" && WORKLOAD=independent ROOMS=6 PLAYERS=10 QUESTIONS=15 node $H http://localhost:8000 2>/dev/null) > $OUT/$V-$(date +%H%M%S).json
    sleep 61   # room creation limit: 30 a minute per address
  done
  (cd "$(dir_of $V)" && COMPOSE_PROJECT_NAME=ll5-$V docker compose $(files_of $V) down -v >/dev/null 2>&1)
}
block p4; block p5; block p5; block p4
echo done
