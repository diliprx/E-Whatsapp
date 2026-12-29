#!/usr/bin/env bash
# Proves a backup is usable WITHOUT touching the live database: restores it into a throwaway container and counts rows.
#   BACKUP_PASSPHRASE_FILE=/secure/path ./scripts/restore-check.sh /backups/freshmart-XXXX.sql.gz.enc
set -euo pipefail
file="${1:?usage: restore-check.sh <backup-file>}"
: "${BACKUP_PASSPHRASE_FILE:?path to a file containing the backup passphrase}"
sha256sum -c "$file.sha256"
name="freshmart-restore-check-$$"
trap 'docker rm -f "$name" >/dev/null 2>&1 || true' EXIT
docker run -d --name "$name" -e POSTGRES_PASSWORD=restorecheck pgvector/pgvector:pg17 >/dev/null
for i in $(seq 1 30); do docker exec "$name" pg_isready -U postgres >/dev/null 2>&1 && break; sleep 1; done
docker exec "$name" psql -U postgres -c 'CREATE ROLE freshmart_migrator; CREATE ROLE freshmart_app; CREATE EXTENSION IF NOT EXISTS vector;' >/dev/null
openssl enc -d -aes-256-cbc -pbkdf2 -iter 600000 -pass "file:$BACKUP_PASSPHRASE_FILE" -in "$file" | gunzip | docker exec -i "$name" psql -U postgres -v ON_ERROR_STOP=1 -q >/dev/null
docker exec "$name" psql -U postgres -t -c "SELECT 'stores', count(*) FROM stores UNION ALL SELECT 'orders', count(*) FROM orders UNION ALL SELECT 'ledger_journals', count(*) FROM ledger_journals"
echo "restore check OK (throwaway container removed)"
