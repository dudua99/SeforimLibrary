#!/usr/bin/env bash
# A workflow step's shell, run beside the steps after it and waited for by a later one.
#
#   background_step.sh start DIR < script   runs it under bash -euo pipefail, in a process group of its own
#   background_step.sh wait DIR MINUTES     prints its whole log, then takes over its outputs or its failure
#   background_step.sh stop DIR             ends whatever still runs, before the files it writes are removed
#
# DIR must not exist yet, and holds the script, its log, its GITHUB_OUTPUT and its exit status. The
# status is written last and renamed into place, so a script that was killed never looks finished.
set -euo pipefail
action=$1; dir=$2

running() {  # the group's leader, and not another process that got its number since
  [ -f "$dir/pid" ] && tr '\0' ' ' < "/proc/$(cat "$dir/pid")/cmdline" 2>/dev/null | grep -qF -- "$dir/script"
}

stop() {
  local signal
  for signal in TERM KILL; do
    running || return 0
    kill "-$signal" -- "-$(cat "$dir/pid")" 2>/dev/null || true
    for _ in 1 2 3 4 5 6 7 8 9 10; do running || return 0; sleep 0.5; done
  done
}

case "$action" in
  start)
    mkdir "$dir"
    { echo 'set -euo pipefail'; cat; } > "$dir/script"
    : > "$dir/outputs"
    # shellcheck disable=SC2016
    GITHUB_OUTPUT=$dir/outputs setsid bash -c '
      echo "$$" > "$2/pid.next"; mv "$2/pid.next" "$2/pid"
      rc=0; bash "$1" || rc=$?
      echo "$rc" > "$2/status.next"; mv "$2/status.next" "$2/status"' _ "$dir/script" "$dir" \
      > "$dir/log" 2>&1 < /dev/null &
    for _ in $(seq 100); do [ ! -f "$dir/pid" ] || exit 0; sleep 0.1; done
    echo "::error::the background work in $dir did not start"; exit 1
    ;;
  wait)
    deadline=$((SECONDS + $3 * 60)); why=""
    while [ ! -f "$dir/status" ]; do
      if ! running && [ ! -f "$dir/status" ]; then why="ended without a result"; break; fi
      if [ "$SECONDS" -ge "$deadline" ]; then why="did not end within $3 minutes"; stop; break; fi
      sleep 1
    done
    cat "$dir/log"
    [ -z "$why" ] || { echo "::error::the background work in $dir $why"; exit 1; }
    rc=$(cat "$dir/status")
    [ "$rc" = 0 ] || { echo "::error::the background work in $dir failed (exit $rc), its log is above"; exit 1; }
    cat "$dir/outputs" >> "$GITHUB_OUTPUT"
    ;;
  stop) stop ;;
  *) echo "usage: background_step.sh start|wait|stop DIR [MINUTES]" >&2; exit 64 ;;
esac
