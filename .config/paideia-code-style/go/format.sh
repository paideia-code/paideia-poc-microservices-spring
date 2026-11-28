#!/usr/bin/env bash
set -euo pipefail

usage() {
  printf 'Uso: bash format.sh <apply|check> <archivo-o-directorio>\n'
}

if [[ $# -ne 2 ]]; then
  usage >&2
  exit 2
fi

mode=$1
target=$2
if [[ "$mode" != apply && "$mode" != check ]]; then
  usage >&2
  exit 2
fi

formatter=gofmt
if [[ -n "${GOFMT_BIN:-}" ]]; then
  formatter=$GOFMT_BIN
fi
if ! command -v "$formatter" >/dev/null 2>&1; then
  printf 'No se encontró gofmt. Instala Go o define GOFMT_BIN con la ruta al ejecutable.\n' >&2
  exit 2
fi
if [[ ! -e "$target" || -L "$target" ]]; then
  printf 'El destino debe ser un archivo o directorio existente, sin enlace simbólico.\n' >&2
  exit 2
fi
if [[ -f "$target" && "$target" != *.go ]]; then
  printf 'El archivo debe tener extensión .go.\n' >&2
  exit 2
fi

count=0
failed=0
format_file() {
  local file=$1
  local output
  if grep -q '^// Code generated .* DO NOT EDIT\.$' "$file"; then
    return
  fi
  count=$((count + 1))
  if [[ "$mode" == apply ]]; then
    "$formatter" -w "$file"
  else
    if ! output=$("$formatter" -l "$file"); then
      printf 'No se pudo comprobar: %s\n' "$file" >&2
      exit 1
    fi
    if [[ -n "$output" ]]; then
      printf 'Formato pendiente: %s\n' "$file" >&2
      failed=1
    fi
  fi
}

if [[ -f "$target" ]]; then
  format_file "$target"
else
  while IFS= read -r -d '' file; do
    format_file "$file"
  done < <(find "$target" -type d \( -name .git -o -name node_modules -o -name vendor -o -name target -o -name build -o -name dist -o -name .cache \) -prune -o -type f -name '*.go' -print0)
fi

if [[ "$failed" -ne 0 ]]; then
  printf 'Hay archivos Go sin formatear. Ejecuta el modo apply.\n' >&2
  exit 1
fi
printf 'Go: %s archivos comprobados; modo %s.\n' "$count" "$mode"
