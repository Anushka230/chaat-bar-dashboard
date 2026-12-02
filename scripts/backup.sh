#!/bin/sh
# Dump the database to a compressed file.   Usage:  scripts/backup.sh [output-dir]
# Local docker compose:  docker compose exec -T db pg_dump -U chaatbar --no-owner chaatbar | gzip > backup.sql.gz
# Managed Postgres (Render/Neon): export DATABASE_URL=postgres://...   then run this script.
set -eu
OUT="${1:-./backups}"; mkdir -p "$OUT"; FILE="$OUT/chaatbar-$(date +%F-%H%M).sql.gz"
if [ -n "${DATABASE_URL:-}" ]; then pg_dump --no-owner "$DATABASE_URL" | gzip > "$FILE"
else docker compose exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" --no-owner "$POSTGRES_DB"' | gzip > "$FILE"; fi
echo "wrote $FILE ($(wc -c < "$FILE") bytes)"
