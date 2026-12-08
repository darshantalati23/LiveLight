#!/bin/sh
# deploy/restore.sh backups/<file>.dump
# Loads the copy into a new database first, and swaps only once that worked. The
# replaced database stays under another name until you drop it.
set -eu
[ -f "${1:-}" ] || { echo "usage: deploy/restore.sh <file.dump>" >&2; exit 1; }
copy=$(realpath "$1")
cd "$(dirname "$0")/.."
old="livelight_$(date -u +%Y%m%d_%H%M%S)"
sql() { docker compose exec -T db psql -U livelight -d postgres -v ON_ERROR_STOP=1 -qc "$1"; }

sql 'DROP DATABASE IF EXISTS livelight_restore'
sql 'CREATE DATABASE livelight_restore'
docker compose exec -T db pg_restore -U livelight -d livelight_restore --exit-on-error < "$copy"

docker compose stop server
# Whatever happens next, the server comes back.
trap 'docker compose up -d --wait server' EXIT
# Both or neither: psql runs one -c as one transaction.
sql "ALTER DATABASE livelight RENAME TO $old; ALTER DATABASE livelight_restore RENAME TO livelight"
echo "Restored. The replaced data is in $old. When you no longer need it:"
echo "  docker compose exec db dropdb -U livelight $old"
