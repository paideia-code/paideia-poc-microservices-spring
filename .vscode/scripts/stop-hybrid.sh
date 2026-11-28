#!/usr/bin/env bash
set -eo pipefail

project_root=$(cd -- "$(dirname -- "$0")/../.." && pwd -P)
dry_run=false
case "${1:-}" in
  '') ;;
  --dry-run) dry_run=true ;;
  *) printf 'Uso: bash .vscode/scripts/stop-hybrid.sh [--dry-run]\n' >&2; exit 2 ;;
esac

windows=false
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) windows=true ;; esac

for tool in jps jcmd; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    printf 'Se necesita %s del JDK para identificar los procesos de esta PoC.\n' "$tool" >&2
    exit 1
  fi
done

canonical_dir() {
  local directory=$1
  if $windows; then directory=$(cygpath -u "$directory"); fi
  directory=$(cd -- "$directory" 2>/dev/null && pwd -P) || return 1
  if $windows; then directory=$(printf '%s' "$directory" | tr '[:upper:]' '[:lower:]'); fi
  printf '%s' "$directory"
}

project_root=$(canonical_dir "$project_root")
decode_property() {
  local value=$1
  value=${value//\\:/:}
  value=${value//\\=/=}
  value=${value//\\#/#}
  value=${value//\\!/!}
  value=${value//\\ / }
  printf '%b' "$value"
}

maven_pids=()
application_pids=()
while read -r pid main_class rest; do
  case "$main_class" in
    org.codehaus.plexus.classworlds.launcher.Launcher|io.paideia.*Application) ;;
    *) continue ;;
  esac

  properties=$(jcmd "$pid" VM.system_properties 2>/dev/null | tr -d '\r') || continue
  directory=''
  java_command=''
  while IFS= read -r property; do
    case "$property" in
      user.dir=*) directory=${property#user.dir=} ;;
      sun.java.command=*) java_command=${property#sun.java.command=} ;;
    esac
  done <<< "$properties"

  # jcmd devuelve valores escapados como C\:\\ruta y spring-boot\:run.
  directory=$(decode_property "$directory")
  java_command=$(decode_property "$java_command")
  directory=$(canonical_dir "$directory") || continue
  case "$directory" in "$project_root"|"$project_root"/*) ;; *) continue ;; esac

  if [[ "$main_class" == org.codehaus.plexus.classworlds.launcher.Launcher ]]; then
    [[ "$java_command" == *spring-boot:run* ]] || continue
    maven_pids+=("$pid")
  else
    application_pids+=("$pid")
  fi
  printf '%s %s (PID %s).\n' "$(if $dry_run; then printf 'Detendría'; else printf 'Identificado'; fi)" "$main_class" "$pid"
done < <(jps -l | tr -d '\r')

# Detener Maven primero evita que el arranque secuencial continúe con otro módulo.
pids=("${maven_pids[@]}" "${application_pids[@]}")
if ! $dry_run; then
  for pid in "${pids[@]}"; do
    if ! jcmd "$pid" VM.version >/dev/null 2>&1; then continue; fi
    if $windows; then
      MSYS2_ARG_CONV_EXCL='*' taskkill.exe /PID "$pid" /T /F >/dev/null
    else
      kill -TERM "$pid"
    fi
  done

  deadline=$((SECONDS + 30))
  while :; do
    remaining=false
    running=$(jps -q | tr -d '\r')
    for pid in "${pids[@]}"; do
      while read -r current; do
        if [[ "$current" == "$pid" ]]; then remaining=true; fi
      done <<< "$running"
    done
    if ! $remaining; then break; fi
    if ((SECONDS >= deadline)); then
      printf 'Quedan procesos Java activos; se conservan sus dependencias Docker.\n' >&2
      exit 1
    fi
    sleep 1
  done
fi

if $dry_run; then
  printf 'Después ejecutaría: docker compose -f docker/compose.yml --profile hybrid down\n'
else
  cd -- "$project_root"
  docker compose -f docker/compose.yml --profile hybrid down
fi
