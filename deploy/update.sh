#!/bin/sh
# Builds and starts whatever is checked out. Also the first installation.
set -eu
cd "$(dirname "$0")/.."
[ -f .env ] || { echo "Copy deploy/env.example to .env and fill it in first." >&2; exit 1; }

# A copy from before the update is the way back if a migration goes wrong.
if [ -n "$(docker compose ps -q db)" ]; then sh deploy/backup.sh; fi

LIVELIGHT_VERSION=$(git rev-parse --short HEAD)
export LIVELIGHT_VERSION
docker compose up -d --build --wait --wait-timeout 600
docker compose ps
