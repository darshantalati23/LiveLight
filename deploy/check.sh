#!/bin/sh
# deploy/check.sh https://your.domain
# Looks at a running hosted site from outside, and changes nothing on it.
# CURL_OPTIONS=-k accepts the private certificate of a local rehearsal.
set -eu
site=${1:?usage: deploy/check.sh https://your.domain}
failed=0
large=$(mktemp)
trap 'rm -f "$large"' EXIT
printf '%070000d' 0 > "$large"

# Every answer is fetched with headers, and judged by one pattern.
check() {
  what=$1 pattern=$2
  shift 2
  # shellcheck disable=SC2086 # several options may be passed
  if curl -sS -i --max-time 15 ${CURL_OPTIONS:-} "$@" | tr -d '\r' | grep -qiE "$pattern"; then
    echo "ok      $what"
  else
    echo "FAILED  $what"
    failed=1
  fi
}

check 'server and database are up'         '"status":"UP"'                       "$site/healthz"
check 'page loads'                         '<div id="root">'                     "$site/"
check 'HTTPS is remembered'                '^strict-transport-security: max-age' "$site/"
check 'only its own scripts run'           "^content-security-policy: .*script-src 'self';" "$site/"
check 'cannot be framed'                   '^x-frame-options: deny'              "$site/"
check 'guests cannot see the console'      '^HTTP/[0-9.]+ 401'                   "$site/api/v1/admin/overview"
check 'other sites cannot send requests'   '^HTTP/[0-9.]+ 403'                   "$site/api/v1/account/sign-in" -H 'Origin: https://elsewhere.example' -H 'Content-Type: application/json' -d '{}'
check 'oversized requests are refused'     '^HTTP/[0-9.]+ 413'                   "$site/api/v1/rooms" -H "Origin: $site" -H 'Content-Type: application/json' --data-binary "@$large"
check 'server internals are not published' '<div id="root">'                     "$site/actuator/env"
exit $failed
