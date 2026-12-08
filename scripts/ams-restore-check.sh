#!/usr/bin/env bash
set -euo pipefail
# Restaura solo en un contenedor nuevo, sin red ni volumen de produccion.
dump=${1:?Ruta del dump}
test -s "$dump"
name="ams-restore-check-$(date +%s)-$$"
cleanup() { docker rm -f -v "$name" > /dev/null; }
trap cleanup EXIT
docker run -d --name "$name" --network none --memory 512m \
  -e POSTGRES_HOST_AUTH_METHOD=trust -e POSTGRES_DB=ams postgres:17.6-alpine > /dev/null
ready=false
for ((i=0; i<60; i++)); do
  if docker exec "$name" pg_isready -U postgres -d ams > /dev/null 2>&1; then ready=true; break; fi
  sleep 1
done
test "$ready" = true
docker exec -i "$name" pg_restore -U postgres -d ams --no-owner --no-privileges --exit-on-error < "$dump"
docker exec "$name" psql -U postgres -d ams -v ON_ERROR_STOP=1 \
  -c 'SELECT count(*) FROM flyway_schema_history WHERE success;' \
  -c 'SELECT count(*) FROM organizations;' -c 'SELECT count(*) FROM assets;'
