#!/bin/sh
set -eu
# Reconstruye cabeceras desde configuracion del operador.
if [ -n "${PUBLIC_APP_URL:-}" ]; then
  host=${PUBLIC_APP_URL#https://}
  case "$PUBLIC_APP_URL" in https://*) ;; *) echo 'PUBLIC_APP_URL requiere HTTPS' >&2; exit 1;; esac
  case "$host" in ''|*[!a-zA-Z0-9.-]*|.*|-*) echo 'PUBLIC_APP_URL requiere hostname sin ruta ni puerto' >&2; exit 1;; esac
  printf 'proxy_set_header Host %s;\nproxy_set_header X-Forwarded-Host %s;\nproxy_set_header X-Forwarded-Proto https;\nproxy_set_header X-Forwarded-Port 443;\n' "$host" "$host" > /etc/nginx/proxy-origin.conf
else
  printf '%s\n' 'proxy_set_header Host $host;' 'proxy_set_header X-Forwarded-Host $host;' 'proxy_set_header X-Forwarded-Proto $scheme;' 'proxy_set_header X-Forwarded-Port $server_port;' > /etc/nginx/proxy-origin.conf
fi
