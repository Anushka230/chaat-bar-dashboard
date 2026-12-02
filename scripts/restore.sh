#!/bin/sh
# Restore a dump made by backup.sh into the docker compose database (replaces the current data).
# Usage:  scripts/restore.sh backups/chaatbar-2026-12-02-0300.sql.gz
set -eu
[ -f "${1:-}" ] || { echo "usage: $0 <dump.sql.gz>"; exit 1; }
printf 'This REPLACES the current database. Type yes to continue: '; read -r a; [ "$a" = yes ] || exit 1
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d postgres -c "DROP DATABASE IF EXISTS \"$POSTGRES_DB\"" -c "CREATE DATABASE \"$POSTGRES_DB\" OWNER \"$POSTGRES_USER\""'
gunzip -c "$1" | docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
docker compose restart backend
