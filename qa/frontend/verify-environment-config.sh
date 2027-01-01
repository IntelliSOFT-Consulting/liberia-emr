#!/usr/bin/env bash
# QA check for config-environment.json, the one frontend configuration file that depends on the
# server (LE-685). Vaccines on an estimated birth date are an interim rule, so this checks that the
# setting is off in the content, the image and the compose files, that true switches it on, that a
# wrong value does not start, and that the rest of the nginx configuration still works.
#
#   qa/frontend/verify-environment-config.sh            # with Docker, in the image's nginx
#   qa/frontend/verify-environment-config.sh --local    # with the nginx of this computer
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
FRONTEND="$ROOT/distribution/frontend"
NAME="lemr-frontend-config-$$"
PORT=18085
LOCAL="${1:-}"
WORK="$(mktemp -d)"
chmod 755 "$WORK"
NGINX_PID=""

stop() {
  [[ -z "$NGINX_PID" ]] || { kill "$NGINX_PID" 2>/dev/null || true; wait "$NGINX_PID" 2>/dev/null || true; NGINX_PID=""; }
  [[ "$LOCAL" == "--local" ]] || docker rm -f "$NAME" >/dev/null 2>&1 || true
}
trap 'stop; rm -rf "$WORK"' EXIT
fail() { echo "FAIL: $*" >&2; exit 1; }

mkdir -p "$WORK/html/openmrs/spa/config"
echo '{"from":"file"}' > "$WORK/html/openmrs/spa/config/config-national.json"
echo '<html><head></head></html>' > "$WORK/html/openmrs/spa/index.html"

start() { # value, or nothing for the default of the Dockerfile
  stop
  local value="${1:-$(sed -n 's/^ENV VACCINES_ON_ESTIMATED_AGE=//p' "$FRONTEND/Dockerfile")}"
  if [[ "$LOCAL" == "--local" ]]; then
    { echo "pid $WORK/nginx.pid; error_log stderr; events {} http { access_log off;"
      sed -e "s|\${VACCINES_ON_ESTIMATED_AGE}|$value|" -e "s|/etc/nginx/snippets|$FRONTEND/snippets|" \
          -e "s|/usr/share/nginx/html|$WORK/html|" -e "s|listen 80;|listen 127.0.0.1:$PORT;|" \
          "$FRONTEND/default.conf.template"
      echo "}"; } > "$WORK/nginx.conf"
    nginx -c "$WORK/nginx.conf" -g 'daemon off;' 2> "$WORK/log" &
    NGINX_PID=$!
  else
    docker run -d --name "$NAME" -p "127.0.0.1:$PORT:80" \
      -e "VACCINES_ON_ESTIMATED_AGE=$value" \
      -e "$(sed -n 's/^ENV \(NGINX_ENVSUBST_FILTER=.*\)/\1/p' "$FRONTEND/Dockerfile")" \
      -v "$FRONTEND/default.conf.template:/etc/nginx/templates/default.conf.template:ro" \
      -v "$FRONTEND/snippets:/etc/nginx/snippets:ro" \
      -v "$WORK/html:/usr/share/nginx/html:ro" nginx:1.27-alpine >/dev/null
  fi
  for _ in $(seq 1 20); do
    curl -fs -o /dev/null "http://127.0.0.1:$PORT/openmrs/spa/" && return 0
    sleep 0.3
  done
  return 1
}
get() { curl -fsS "http://127.0.0.1:$PORT/openmrs/spa/$1"; }
setting() {
  get config/config-environment.json | python3 -c '
import json, sys
c = json.load(sys.stdin)
print(c.get("@liberiaemr/esm-liberia-patient-chart-extension", {}).get("routineImmunizations", {}).get("vaccinesOnEstimatedAge"))'
}

python3 - "$ROOT" <<'PY' || fail "the setting is not false in config-national.json"
import json, sys
c = json.load(open(sys.argv[1] + "/content-packages/content-liberia-national/configuration/frontend_configuration/config-national.json"))
sys.exit(c["@liberiaemr/esm-liberia-patient-chart-extension"]["routineImmunizations"]["vaccinesOnEstimatedAge"] is not False)
PY
for stack in facility central; do
  grep -qF 'VACCINES_ON_ESTIMATED_AGE: "${VACCINES_ON_ESTIMATED_AGE:-false}"' \
    "$ROOT/distribution/compose/$stack/docker-compose.yml" || fail "$stack compose file: the default is not false"
done
echo "ok: off in the national configuration and both compose files"

start || fail "nginx did not start with the default"
[[ "$(setting)" == None ]] || fail "the image's default changes the setting"
echo "ok: the image's default adds nothing"

start true || fail "nginx did not start with true"
[[ "$(setting)" == True ]] || fail "true does not switch the setting on"
curl -fsSI "http://127.0.0.1:$PORT/openmrs/spa/config/config-environment.json" | grep -qi '^cache-control: no-store' || fail "the answer can be cached"
[[ "$(get config/config-national.json)" == '{"from":"file"}' ]] || fail "other configuration files are not served"
get some/page | grep -q 'time-picker' || fail "an unknown path does not open the application"
echo "ok: true switches it on, and the other addresses are as before"

if start yes 2>/dev/null; then fail "nginx started with a wrong value"; fi
echo "ok: a wrong value does not start"
