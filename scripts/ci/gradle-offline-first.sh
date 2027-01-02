#!/usr/bin/env bash
# Runs a Gradle command `--offline` first on an exact Gradle cache hit (GRADLE_CACHE_HIT=true).
# Only a failure whose output names a missing library in offline mode ("No cached version",
# "offline mode") falls back to online; any other failure exits immediately with Gradle's own exit
# code. Online, download/resolution steps (downloadDependencies, :androidApp:listShippedLibraries)
# are retried with growing waits while any build tasks run once.
set -euo pipefail

if [ "$#" -eq 0 ]; then
  echo "usage: $0 <gradle arguments...>" >&2
  exit 2
fi

gradle="${GRADLEW:-./gradlew}"
tries="${GRADLE_DOWNLOAD_TRIES:-4}"
retry_delay="${GRADLE_RETRY_DELAY:-60}"

if [ "${GRADLE_CACHE_HIT:-}" = true ]; then
  log=$(mktemp)
  trap 'rm -f "$log"' EXIT
  set +e
  "$gradle" --offline "$@" 2>&1 | tee "$log"
  rc=${PIPESTATUS[0]}
  set -e
  if [ "$rc" -eq 0 ]; then
    exit 0
  fi
  if ! grep -qE 'No cached version|offline mode' "$log"; then
    exit "$rc"
  fi
  echo "::warning::offline Gradle missed a library; falling back to online"
fi

# Split download/resolution tasks from build tasks so online retries only re-run downloads, never
# a failing Kotlin, Rust or R8 build.
has_download=false
has_list_shipped=false
flags=()
build_args=()
for arg in "$@"; do
  case "$arg" in
    downloadDependencies)
      has_download=true
      ;;
    :androidApp:listShippedLibraries)
      has_list_shipped=true
      build_args+=("$arg")
      ;;
    -*)
      flags+=("$arg")
      build_args+=("$arg")
      ;;
    *)
      build_args+=("$arg")
      ;;
  esac
done

retry_task() {
  local i=1 rc=0
  while [ "$i" -le "$tries" ]; do
    set +e
    "$gradle" "$@"
    rc=$?
    set -e
    if [ "$rc" -eq 0 ]; then
      return 0
    fi
    if [ "$i" -eq "$tries" ]; then
      return "$rc"
    fi
    sleep $((i * retry_delay))
    i=$((i + 1))
  done
}

if [ "$has_download" = true ]; then
  retry_task ${flags[@]+"${flags[@]}"} downloadDependencies
  if [ "${#build_args[@]}" -gt "${#flags[@]}" ]; then
    "$gradle" "${build_args[@]}"
  fi
elif [ "$has_list_shipped" = true ] && [ "${#build_args[@]}" -eq "$((${#flags[@]} + 1))" ]; then
  retry_task "${build_args[@]}"
else
  "$gradle" "$@"
fi
