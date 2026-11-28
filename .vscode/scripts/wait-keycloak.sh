#!/usr/bin/env bash
set -euo pipefail

url="${1:-http://localhost:8090/realms/paideia/.well-known/openid-configuration}"
timeout_seconds="${2:-120}"

if ! command -v curl >/dev/null 2>&1; then
  printf 'Se necesita curl para comprobar Keycloak.\n' >&2
  exit 127
fi

deadline=$((SECONDS + timeout_seconds))
while ((SECONDS < deadline)); do
  status=$(curl --silent --output /dev/null --write-out '%{http_code}' \
    --connect-timeout 2 --max-time 2 "$url") || status=000

  if [[ "$status" == "200" ]]; then
    printf 'KEYCLOAK READY\n'
    exit 0
  fi

  sleep 2
done

printf 'Keycloak no respondió en %s segundos: %s\n' "$timeout_seconds" "$url" >&2
exit 1
