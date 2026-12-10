#!/bin/sh
# deploy/check.sh https://your.domain
# Looks at a running hosted site from outside, and changes nothing on it.
# CURL_OPTIONS=-k accepts the private certificate of a local rehearsal.
# shellcheck disable=SC2086 # $upgrade and CURL_OPTIONS each hold several options
set -eu
site=${1:?usage: deploy/check.sh https://your.domain}
failed=0
large=$(mktemp)
trap 'rm -f "$large"' EXIT
printf '%070000d' 0 > "$large"
upgrade='--no-show-error -H Connection:Upgrade -H Upgrade:websocket -H Sec-WebSocket-Version:13 -H Sec-WebSocket-Key:AAAAAAAAAAAAAAAAAAAAAA=='

# Every answer is fetched with headers, and judged by one pattern.
check() {
  what=$1 pattern=$2
  shift 2
  if curl -sS -i --max-time 15 ${CURL_OPTIONS:-} "$@" | tr -d '\r' | grep -qiE "$pattern"; then
    echo "ok      $what"
  else
    echo "FAILED  $what"
    failed=1
  fi
}

# The opposite: the pattern must not be in the answer, or there must be no answer at all.
missing() {
  what=$1 pattern=$2
  shift 2
  if curl -sS -i --max-time 15 ${CURL_OPTIONS:-} "$@" 2>/dev/null | tr -d '\r' | grep -qiE "$pattern"; then
    echo "FAILED  $what"
    failed=1
  else
    echo "ok      $what"
  fi
}
host=$(printf '%s' "$site" | sed -E 's#^[a-z]+://([^/:]+).*#\1#')

check 'server and database are up'         '"status":"UP"'                       "$site/healthz"
check 'page loads'                         '<div id="root">'                     "$site/"
check 'HTTPS is remembered'                '^strict-transport-security: max-age' "$site/"
check 'only its own scripts run'           "^content-security-policy: .*script-src 'self';" "$site/"
check 'cannot be framed'                   '^x-frame-options: deny'              "$site/"
check 'guests cannot see the console'      '^HTTP/[0-9.]+ 401'                   "$site/api/v1/admin/overview"
check 'other sites cannot send requests'   '^HTTP/[0-9.]+ 403'                   "$site/api/v1/account/sign-in" -H 'Origin: https://elsewhere.example' -H 'Content-Type: application/json' -d '{}'
check 'oversized requests are refused'     '^HTTP/[0-9.]+ 413'                   "$site/api/v1/rooms" -H "Origin: $site" -H 'Content-Type: application/json' --data-binary "@$large"
check 'live connections get through'       '^HTTP/1.1 101'                       --http1.1 --max-time 3 "$site/api/v1/rooms/00000/live?role=display" -H "Origin: $site" $upgrade
check 'other sites cannot connect'         '^HTTP/1.1 403'                       --http1.1 --max-time 3 "$site/api/v1/rooms/00000/live?role=display" -H 'Origin: https://elsewhere.example' $upgrade
check 'server internals are not published' '<div id="root">'                     "$site/actuator/env"
# Metrics are on the private management port: through the site they must not appear, and that
# port must not answer from outside at all.
missing 'metrics are not published'        '^# TYPE'                             "$site/actuator/prometheus"
missing 'the management port is closed'    '.'                                   --max-time 5 "http://$host:9090/actuator/prometheus"
exit $failed
