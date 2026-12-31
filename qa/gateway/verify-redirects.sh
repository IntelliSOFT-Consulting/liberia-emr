#!/usr/bin/env bash
# QA check for redirects through the gateway (LE-381): the backend sees plain HTTP and builds
# http:// redirects, and central publishes no port 80, so the gateway must hand the browser
# https:// on its own host. A redirect to any other host must pass through unchanged.
#
#   qa/gateway/verify-redirects.sh --gateway-image <image>
#
# Runs the gateway image, with the legacy admin UI allowed and then blocked, against a stub
# (stub.conf, on the same image) in place of the backend and frontend. Self-contained: a
# throwaway certificate, a private network, no published ports. Needs docker and openssl.
set -euo pipefail

IMAGE=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --gateway-image) IMAGE="$2"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
[[ -n "$IMAGE" ]] || { echo "--gateway-image is required" >&2; exit 2; }

HERE="$(cd "$(dirname "$0")" && pwd)"
RUN_ID="lemr-redirect-$$"
HOST="central.liberiaemr.test"
WORK="$(mktemp -d)"
cleanup() {
  docker rm -fv "$RUN_ID-gateway" "$RUN_ID-stub" >/dev/null 2>&1 || true
  docker network rm "$RUN_ID" >/dev/null 2>&1 || true
  rm -rf "$WORK"
}
trap cleanup EXIT

openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=$HOST" \
  -keyout "$WORK/privkey.pem" -out "$WORK/fullchain.pem" 2>/dev/null
chmod -R a+rX "$WORK"

docker network create "$RUN_ID" >/dev/null
docker run -d --name "$RUN_ID-stub" --network "$RUN_ID" --network-alias backend --network-alias frontend \
  -v "$HERE/stub.conf:/stub.conf:ro" --entrypoint nginx "$IMAGE" -c /stub.conf -g 'daemon off;' >/dev/null

start_gateway() { # LEGACY_ADMIN_UI value
  docker rm -fv "$RUN_ID-gateway" >/dev/null 2>&1 || true
  docker run -d --name "$RUN_ID-gateway" --network "$RUN_ID" -e LEGACY_ADMIN_UI="$1" \
    -v "$WORK:/etc/nginx/certs:ro" "$IMAGE" >/dev/null
  for _ in $(seq 1 30); do
    [[ "$(request /)" == 302\ * ]] && return
    sleep 1
  done
  echo "FAIL: the gateway did not start with LEGACY_ADMIN_UI=$1" >&2
  docker logs --tail 20 "$RUN_ID-gateway" >&2
  exit 1
}
request() { # path [curl args...]: prints "<status> <Location as sent>"
  local path="$1"; shift
  docker exec "$RUN_ID-gateway" curl -sk -o /dev/null -D - --resolve "$HOST:443:127.0.0.1" "$@" \
    "https://$HOST$path" 2>/dev/null \
    | tr -d '\r' | awk 'NR==1 {s=$2} tolower($1)=="location:" {l=$2} END {print s " " l}' || true
}

FAILED=0
PASSES=0
expect() { # name want path [curl args...]
  local name="$1" want="$2" got
  shift 2
  got="$(request "$@")"
  if [[ "$got" == "$want" ]]; then
    echo "PASS [$name]"; PASSES=$((PASSES + 1))
  else
    echo "FAIL [$name]: expected '$want', got '$got'" >&2; FAILED=$((FAILED + 1))
  fi
}

for admin in true false; do
  echo "== LEGACY_ADMIN_UI=$admin =="
  start_gateway "$admin"
  if [[ "$admin" == true ]]; then
    expect "a logged-out admin request goes to the login page on https" \
      "302 https://$HOST/openmrs/login.htm" /openmrs/admin/index.htm
    expect "the bare address is the backend's" "302 https://$HOST/openmrs/login.htm" /openmrs/
  else
    expect "the bare address opens the application" "302 https://$HOST/openmrs/spa/" /openmrs/
    expect "the admin UI is blocked at the gateway, with no redirect" "404 " /openmrs/admin/index.htm
  fi
  # One path for each location that proxies to the backend or the frontend.
  for path in /openmrs/ws/rest/v1/x /openmrs/ws/rest/v1/patientdocuments/x /openmrs/spa/x; do
    expect "$path: this host" "302 https://$HOST/openmrs/login.htm" "$path"
    for origin in "$HOST:80" "$HOST:8080" backend:8080 backend frontend:80 frontend; do
      expect "$path: http://$origin" "302 https://$HOST/openmrs/a?b=c" "$path?to=http://$origin/openmrs/a?b=c"
    done
    for other in "https://$HOST/openmrs/a" http://example.org/openmrs/a https://example.org/a \
      "http://$HOST.example.org/a" http://backend.example.org/a "http://example.org/?u=http://$HOST/"; do
      expect "$path: $other is left alone" "302 $other" "$path?to=$other"
    done
  done
  expect "a forwarded header from the client changes nothing" "302 https://$HOST/openmrs/login.htm" \
    /openmrs/ws/rest/v1/x -H 'X-Forwarded-Proto: http' -H 'X-Forwarded-Host: example.org'
done

[[ "$FAILED" -eq 0 ]] || { echo "FAIL: $FAILED redirect check(s) failed" >&2; exit 1; }
echo "PASS: all $PASSES redirect checks held"
