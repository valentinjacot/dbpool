#!/usr/bin/env bash
# Memory-leak scenario driver (no k6 required). Independent of the orders
# pool overload (overload.sh / scenario.sh): it switches on the leaky
# snapshot cache in inventory and sends steady traffic to /api/inventory.
# Every request then keeps KB_PER_REQUEST KB on the heap, forever.
#
# Two-stage arc:
#   1. run    Leak grows to the safety cap (default 150 MB): heap climbs to
#             ~85% of 256 MB and stays there. No user impact yet - only
#             heap monitoring sees it. This is the early-detection window.
#   2. crash  Removes the cap while traffic continues: once the heap is
#             full the JVM goes into a GC death spiral within ~30s
#             (timeouts, OutOfMemoryError), and the failure propagates to
#             checkout and frontend. The JVM cannot recover on its own.
#   recover   Resets the cache; if inventory no longer answers (after a
#             crash it will not), restarts the container.
#
# Leak speed = RATE_PER_SEC * KB_PER_REQUEST. Defaults (5/s * 64 KB = 320 KB/s)
# reach the 150 MB cap in about 8 minutes.
#
# Usage:
#   ./memleak.sh run   [rate_per_sec] [duration_seconds] [kb_per_request]
#   ./memleak.sh crash [rate_per_sec] [duration_seconds] [kb_per_request]
#   ./memleak.sh start [kb_per_request]   switch leak on, no traffic
#   ./memleak.sh stop                     stop growing, keep memory
#   ./memleak.sh reset                    stop and free memory
#   ./memleak.sh recover                  reset, or restart inventory if hung
#   ./memleak.sh status                   leak state + heap usage
#
# Env: INVENTORY_URL (default http://localhost:8082), LEAK_MAX_MB (cap
# for run/start; default: the service's own, 150).
set -euo pipefail

INVENTORY_URL="${INVENTORY_URL:-http://localhost:8082}"
ADMIN="${INVENTORY_URL}/api/inventory/admin/leak"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

metric_mb() {
    curl -s --max-time 3 "${INVENTORY_URL}/actuator/metrics/$1?tag=area:heap" \
        | sed -n 's/.*"value":\([0-9.E+-]*\).*/\1/p' \
        | awk '{ printf "%.0f", $1 / 1048576 }' || true
}

progress() {
    local retained
    # || true: a hung JVM makes curl time out, which must not end the run
    retained=$(curl -s --max-time 3 "$ADMIN" | sed -n 's/.*"retainedMb":\([0-9]*\).*/\1/p' || true)
    if [ -z "$retained" ]; then
        echo "  $(date +%H:%M:%S)  inventory NOT RESPONDING"
    else
        echo "  $(date +%H:%M:%S)  heap $(metric_mb jvm.memory.used) MB / $(metric_mb jvm.memory.max) MB, leaked ${retained} MB"
    fi
}

start_leak() {
    local kb="$1" max="${2:-}" query="kbPerRequest=$1"
    [ -n "$max" ] && query="${query}&maxMb=${max}"
    echo "Leak ON (${kb} KB per /api/inventory request): $(curl -s --max-time 5 -X POST "${ADMIN}/start?${query}")"
}

drive() {
    local rate="$1" duration="$2" kb="$3" interval results_file end next_report
    interval=$(awk "BEGIN { print 1 / ${rate} }")
    echo "Driving ${rate} req/s against ${INVENTORY_URL}/api/inventory for ${duration}s (~$(( rate * kb )) KB/s leaked)"
    echo "Ctrl-C stops traffic (leaked memory stays); './memleak.sh recover' to clean up."

    results_file=$(mktemp)
    # shellcheck disable=SC2064
    trap "curl -s -o /dev/null --max-time 5 -X POST '${ADMIN}/stop' || true; echo; echo '--- summary (HTTP status, 000 = timeout) ---'; sort '$results_file' | uniq -c | sort -rn; rm -f '$results_file'" EXIT

    end=$(( $(date +%s) + duration ))
    next_report=$(( $(date +%s) + 30 ))
    while [ "$(date +%s)" -lt "$end" ]; do
        # fire-and-forget so a slow (GC-bound) JVM does not lower the rate
        curl -s -o /dev/null -w "%{http_code}\n" --max-time 10 "${INVENTORY_URL}/api/inventory" >> "$results_file" &
        sleep "$interval"
        if [ "$(date +%s)" -ge "$next_report" ]; then
            progress
            next_report=$(( $(date +%s) + 30 ))
        fi
    done
    wait
}

cmd="${1:-status}"
case "$cmd" in
    run)
        start_leak "${4:-64}" "${LEAK_MAX_MB:-}"
        drive "${2:-5}" "${3:-600}" "${4:-64}"
        ;;
    crash)
        start_leak "${4:-64}" 0
        drive "${2:-5}" "${3:-180}" "${4:-64}"
        ;;
    start)  start_leak "${2:-64}" "${LEAK_MAX_MB:-}" ;;
    stop)   curl -s --max-time 5 -X POST "${ADMIN}/stop"; echo ;;
    reset)  curl -s --max-time 5 -X POST "${ADMIN}/reset"; echo ;;
    recover)
        if curl -s --max-time 10 -X POST "${ADMIN}/reset"; then
            echo
        else
            echo "inventory not responding (GC death spiral) - restarting container"
            (cd "$SCRIPT_DIR/.." && docker compose restart inventory)
            until curl -sf --max-time 3 "${INVENTORY_URL}/actuator/health" > /dev/null 2>&1; do sleep 3; done
            echo "inventory back up"
        fi
        ;;
    status)
        echo "leak:  $(curl -s --max-time 3 "$ADMIN" || echo 'NOT RESPONDING')"
        progress
        ;;
    *) echo "usage: $0 run|crash|start|stop|reset|recover|status" >&2; exit 1 ;;
esac
