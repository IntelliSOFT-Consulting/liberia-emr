#!/bin/sh
# Checks from outside OpenMRS that the liberiaemr module and its filters are running, and says so
# in three places: this container's health status, its log, and metrics for Prometheus, whose
# alert reaches an administrator (rules-*.yml, group application).
#
# The module answers UP at /ws/liberiaemr/health only when it is started and every one of its
# filters ran on that same request. No other answer counts.
#
# A server that is starting serves no records yet, and can take 45 minutes or more. So a missing
# UP counts only while the server says it has started and answers REST or FHIR, and only from the
# third check in a row. Until then nothing is concluded, and the last result stands.
#
# It only reads. It never restarts or stops anything.
#
#   module-check.sh            check every INTERVAL_SECONDS, serve :9104/metrics
#   module-check.sh --once     check once, print the metrics
#   module-check.sh --status   for the container's health check: fails when the module is not running
#
# Runs in the gateway image, which every stack has: it needs sh, curl and nginx.
set -eu

BACKEND_URL="${BACKEND_URL:-http://backend:8080/openmrs}"
INTERVAL_SECONDS="${INTERVAL_SECONDS:-60}"
FAIL_AFTER="${FAIL_AFTER:-3}"
WORK="${WORK_DIR:-/tmp/module-check}"
PORT="${PORT:-9104}"
STATE="$WORK/state"

log() { echo "$(date -u +%Y-%m-%dT%H:%M:%SZ) module-check: $*" >&2; }

state_get() { [ ! -f "$STATE" ] || sed -n "s/^$1=//p" "$STATE"; }

up() { [ "$(curl -s -m 10 -w ' %{http_code}' "$BACKEND_URL/ws/liberiaemr/health" 2>/dev/null)" = '{"status":"UP"} 200' ]; }

# These answer anybody, and hold no record.
answers() { [ "$(curl -s -m 20 -o /dev/null -w '%{http_code}' "$BACKEND_URL/$1" 2>/dev/null)" = 200 ]; }
serving() { answers health/started && { answers ws/rest/v1/session || answers ws/fhir2/R4/metadata; }; }

check() {
  now="$(date -u +%s)"
  running="$(state_get running)"          # 1, 0, or empty until the first result
  misses="$(state_get misses)"
  unanswered="$(state_get unanswered)"    # since when the server is not ready
  before="$running"

  if up; then
    running=1; misses=0; unanswered=
  elif serving; then
    misses=$((${misses:-0} + 1)); unanswered=
    [ "$misses" -lt "$FAIL_AFTER" ] || running=0
  else
    misses=0
    if [ -z "$unanswered" ]; then
      unanswered="$now"
      log "waiting: the server is not ready"
    fi
  fi

  if [ "$running" != "$before" ]; then
    if [ "$running" = 1 ]; then
      log "OK: the liberiaemr module and its filters are running"
    else
      log "ERROR: the liberiaemr module or its filters are not running. See docs/runbooks/module-check.md"
    fi
  elif [ "$running" = 0 ] && [ "$misses" -gt 0 ] && [ $((misses % 60)) = 0 ]; then
    log "ERROR: still not running after $misses checks. See docs/runbooks/module-check.md"
  fi

  printf 'running=%s\nmisses=%s\nunanswered=%s\nlast_run=%s\n' "$running" "$misses" "$unanswered" "$now" > "$STATE.tmp"
  mv "$STATE.tmp" "$STATE"

  {
    # Absent until there is a first result.
    if [ -n "$running" ]; then
      echo "# TYPE liberiaemr_module_running gauge"
      echo "liberiaemr_module_running $running"
    fi
    echo "# TYPE liberiaemr_module_check_unanswered_seconds gauge"
    echo "liberiaemr_module_check_unanswered_seconds $((now - ${unanswered:-$now}))"
    echo "# TYPE liberiaemr_module_check_last_run_seconds gauge"
    echo "liberiaemr_module_check_last_run_seconds $now"
  } > "$WORK/www/metrics.tmp"
  mv "$WORK/www/metrics.tmp" "$WORK/www/metrics"
}

case "${1:-}" in
  --status)
    last="$(state_get last_run)"
    [ -n "$last" ] || { echo "no check yet"; exit 0; }
    [ $(($(date -u +%s) - last)) -lt $((INTERVAL_SECONDS * 5)) ] || { echo "the check has stopped"; exit 1; }
    case "$(state_get running)" in
      1) echo "running" ;;
      0) echo "the liberiaemr module or its filters are not running"; exit 1 ;;
      *) echo "waiting for the server" ;;
    esac
    exit 0 ;;
  --once)
    mkdir -p "$WORK/www"
    check
    cat "$WORK/www/metrics"
    exit 0 ;;
  "") ;;
  *) echo "usage: $0 [--once|--status]" >&2; exit 2 ;;
esac

mkdir -p "$WORK/www"
check
cat > "$WORK/nginx.conf" <<EOF
worker_processes 1;
pid $WORK/nginx.pid;
error_log stderr warn;
events { worker_connections 32; }
http {
  access_log off;
  client_body_temp_path $WORK/body;
  proxy_temp_path $WORK/proxy;
  fastcgi_temp_path $WORK/fastcgi;
  uwsgi_temp_path $WORK/uwsgi;
  scgi_temp_path $WORK/scgi;
  server {
    listen $PORT;
    root $WORK/www;
    default_type text/plain;
    location / { return 404; }
    location = /metrics { }
  }
}
EOF
nginx -e stderr -c "$WORK/nginx.conf" -g 'daemon off;' &
nginx_pid=$!
trap 'kill "$nginx_pid" 2>/dev/null; exit 0' TERM INT
while sleep "$INTERVAL_SECONDS" & wait $!; do
  # Docker starts this container again without it, and Prometheus sees the gap.
  kill -0 "$nginx_pid" 2>/dev/null || { log "the metrics server stopped"; exit 1; }
  check
done
