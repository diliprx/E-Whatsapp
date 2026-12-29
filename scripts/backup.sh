#!/usr/bin/env bash
# Encrypted database backup. Run from the repo root on the server:  BACKUP_PASSPHRASE_FILE=/secure/path ./scripts/backup.sh /backups
# The passphrase lives in a file outside git and OUTSIDE the backup folder. Keep a copy of the passphrase somewhere separate: without it a backup is unreadable.
set -euo pipefail
dest="${1:?usage: backup.sh <backup-directory>}"
: "${BACKUP_PASSPHRASE_FILE:?path to a file containing the backup passphrase}"
[ -r "$BACKUP_PASSPHRASE_FILE" ] || { echo "cannot read passphrase file" >&2; exit 1; }
umask 077
mkdir -p "$dest"
stamp="$(date -u +%Y%m%dT%H%M%SZ)"
out="$dest/freshmart-$stamp.sql.gz.enc"
docker compose -f docker-compose.prod.yml exec -T postgres sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" --no-owner --format=plain' \
  | gzip -9 \
  | openssl enc -aes-256-cbc -pbkdf2 -iter 600000 -salt -pass "file:$BACKUP_PASSPHRASE_FILE" -out "$out"
sha256sum "$out" > "$out.sha256"
echo "wrote $out"
