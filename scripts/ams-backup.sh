#!/usr/bin/env bash
set -euo pipefail
umask 077
# Uso: bash scripts/ams-backup.sh PROYECTO_COMPOSE ENV_FILE DIRECTORIO_EXTERNO
project=${1:?Proyecto Compose exacto de AMS}
env_file=${2:?Archivo de variables privado}
destination=${3:?Directorio de backups fuera del volumen}
mkdir -p "$destination"
destination=$(cd "$destination" && pwd)
compose=(docker compose --project-name "$project" --env-file "$env_file" -f docker-compose.production.yml)
file="$destination/ams-$(date -u +%Y%m%dT%H%M%SZ)-$$.dump"
trap 'rm -f -- "$file.partial"' EXIT
"${compose[@]}" exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" -d ams -Fc' > "$file.partial"
test -s "$file.partial"
"${compose[@]}" exec -T db pg_restore --list < "$file.partial" > /dev/null
mv -- "$file.partial" "$file"
sha256sum "$file" > "$file.sha256"
printf 'Backup verificado estructuralmente: %s\n' "$file"
