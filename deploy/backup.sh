#!/bin/sh
# Writes one compressed copy of the database to backups/ and drops copies older
# than 14 days. Copies hold names, scores and password hashes: keep them private.
set -eu
cd "$(dirname "$0")/.."
umask 077
mkdir -p backups
file="backups/livelight-$(date -u +%Y%m%d-%H%M%S).dump"

# Under a temporary name until it is known to be readable.
trap 'rm -f "$file.part"' EXIT
docker compose exec -T db pg_dump -U livelight -Fc livelight > "$file.part"
docker compose exec -T db pg_restore --list < "$file.part" > /dev/null
mv "$file.part" "$file"

find backups -name 'livelight-*.dump' -mtime +14 -delete
echo "$file"
