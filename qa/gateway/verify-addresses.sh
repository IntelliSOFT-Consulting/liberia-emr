#!/usr/bin/env bash
# QA check for the addresses that the gateway passes on (LE-679). With LEGACY_ADMIN_UI=false the
# gateway passes on only the addresses that the system needs, and answers 404 for the rest.
#
#   qa/gateway/verify-addresses.sh --gateway-image <image>
#   qa/gateway/verify-addresses.sh --nginx <path to nginx>
#
# Runs the gateway's own configuration against a stub (stub.conf) in place of the backend and the
# frontend. The stub sends back the address it received, so each row shows whether a request
# arrived, and as what. --gateway-image tests the built image (docker). --nginx tests the files in
# distribution/gateway with an nginx on this machine, for a machine without docker.
# Self-contained: a throwaway certificate, no published ports. Needs openssl, and curl with --nginx.
#
# The two tables below are the reference: an address added to the gateway is added here too.
set -euo pipefail

IMAGE="" NGINX=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --gateway-image) IMAGE="$2"; shift 2 ;;
    --nginx)         NGINX="$2"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
[[ -n "$IMAGE" || -n "$NGINX" ]] || { echo "--gateway-image or --nginx is required" >&2; exit 2; }

HERE="$(cd "$(dirname "$0")" && pwd)"
GATEWAY="$HERE/../../distribution/gateway"
RUN_ID="lemr-addresses-$$"
HOST="facility.liberiaemr.test"
WORK="$(mktemp -d)"
cleanup() {
  if [[ -n "$IMAGE" ]]; then
    docker rm -fv "$RUN_ID-gateway" "$RUN_ID-stub" >/dev/null 2>&1 || true
    docker network rm "$RUN_ID" >/dev/null 2>&1 || true
  else
    for pid in "$WORK"/*.pid; do [[ -s "$pid" ]] && kill "$(cat "$pid")" 2>/dev/null || true; done
  fi
  rm -rf "$WORK"
}
trap cleanup EXIT

openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=$HOST" \
  -keyout "$WORK/privkey.pem" -out "$WORK/fullchain.pem" 2>/dev/null
chmod -R a+rX "$WORK"

if [[ -n "$IMAGE" ]]; then
  HTTP_PORT=80 HTTPS_PORT=443
  docker network create "$RUN_ID" >/dev/null
  docker run -d --name "$RUN_ID-stub" --network "$RUN_ID" --network-alias backend --network-alias frontend \
    -v "$HERE/stub.conf:/stub.conf:ro" --entrypoint nginx "$IMAGE" -c /stub.conf -g 'daemon off;' >/dev/null
else
  HTTP_PORT=18080 HTTPS_PORT=18443
  sed -e "s|/tmp/stub.pid|$WORK/stub.pid|" -e "s/listen 80;/listen 127.0.0.1:18081;/" \
    -e "s/listen 8080;/listen 127.0.0.1:18082;/" "$HERE/stub.conf" > "$WORK/stub.conf"
  "$NGINX" -p "$WORK" -c "$WORK/stub.conf"
fi

run_curl() { # [curl args...]
  local curl=(curl)
  [[ -z "$IMAGE" ]] || curl=(docker exec "$RUN_ID-gateway" curl)
  "${curl[@]}" -sk --noproxy "$HOST" --path-as-is --max-time 20 -o /dev/null -D - \
    --resolve "$HOST:$HTTPS_PORT:127.0.0.1" --resolve "$HOST:$HTTP_PORT:127.0.0.1" "$@" 2>/dev/null
}

start_gateway() { # LEGACY_ADMIN_UI value
  if [[ -n "$IMAGE" ]]; then
    docker rm -fv "$RUN_ID-gateway" >/dev/null 2>&1 || true
    docker run -d --name "$RUN_ID-gateway" --network "$RUN_ID" -e LEGACY_ADMIN_UI="$1" \
      -v "$WORK:/etc/nginx/certs:ro" "$IMAGE" >/dev/null
  else
    [[ ! -s "$WORK/gateway.pid" ]] || { kill "$(cat "$WORK/gateway.pid")"; sleep 1; }
    rm -rf "$WORK/snippets"
    mkdir "$WORK/snippets"
    # What the image's entrypoint does, and local names in place of the compose network's.
    local local_names=(-e "s|/etc/nginx/snippets/|$WORK/snippets/|" -e "s|/etc/nginx/certs/|$WORK/|"
      -e "s|\${LEGACY_ADMIN_UI}|$1|" -e "s|http://backend:8080|http://127.0.0.1:18082|"
      -e "s|http://frontend:80/|http://127.0.0.1:18081/|"
      -e "s/listen 80;/listen 127.0.0.1:$HTTP_PORT;/" -e "s/listen 443 ssl;/listen 127.0.0.1:$HTTPS_PORT ssl;/")
    # "http2 on" needs nginx 1.25. An older one has it on the listen line.
    "$NGINX" -v 2>&1 | grep -qE 'nginx/1\.(1[0-9]|2[0-4])\.' \
      && local_names+=(-e "/^ *http2 on;/d" -e "s/$HTTPS_PORT ssl;/$HTTPS_PORT ssl http2;/")
    for file in "$GATEWAY"/snippets/*.conf; do
      sed "${local_names[@]}" "$file" > "$WORK/snippets/$(basename "$file")"
    done
    { echo "events {}"; echo "pid $WORK/gateway.pid;"; echo "error_log $WORK/error.log;"
      echo "http { access_log off;"
      sed "${local_names[@]}" "$GATEWAY/default.conf.template"
      echo "}"; } > "$WORK/gateway.conf"
    "$NGINX" -p "$WORK" -c "$WORK/gateway.conf"
  fi
  for _ in $(seq 1 30); do
    if [[ "$(run_curl "https://$HOST:$HTTPS_PORT/" | head -1)" == *" 302"* ]]; then return; fi
    sleep 1
  done
  echo "FAIL: the gateway did not start with LEGACY_ADMIN_UI=$1" >&2
  exit 1
}

# Prints "<status> <what the stub received, or ->". A status without it is the gateway's own.
request() { # path [curl args...]
  local path="$1"; shift
  run_curl "$@" "https://$HOST:$HTTPS_PORT$path" | tr -d '\r' \
    | awk 'toupper($1) ~ /^HTTP/ {s=$2; r="-"} tolower($1)=="x-received:" {r=$2" "$3} END {print s " " r}' || true
}

FAILED=0 PASSES=0
expect() { # want path [curl args...]
  local want="$1" got
  shift
  got="$(request "$@")"
  if [[ "$got" == "$want" ]]; then
    PASSES=$((PASSES + 1))
  else
    echo "FAIL [$*]: expected '$want', got '$got'" >&2; FAILED=$((FAILED + 1))
  fi
}

# --- What the system needs. It arrives unchanged, query included. ---
U=0a1b2c3d-0000-4000-8000-000000000001
NEEDED=(
  # The application itself.
  /openmrs/spa/
  /openmrs/spa/login
  /openmrs/spa/importmap.json
  /openmrs/spa/config/config-national.json
  "/openmrs/spa/patient/$U/chart/Forms"
  # REST: sign-in and sign-out, password, records, attachments, forms, reports, modules, central.
  /openmrs/ws/rest/v1/session
  /openmrs/ws/rest/v1/password
  "/openmrs/ws/rest/v1/patient?q=Mary%20K&v=custom:(uuid,display)&limit=10"
  "/openmrs/ws/rest/v1/encounter/$U?v=custom:(uuid,obs:(uuid,display))"
  "/openmrs/ws/rest/v1/concept?code=CIEL:5089&a=%3B%25%2F..%2F&b=x;y=z.form"
  /openmrs/ws/rest/v1/attachment
  "/openmrs/ws/rest/v1/attachment/$U/bytes?view=complexdata.view.thumbnail"
  "/openmrs/ws/rest/v1/o3/forms/$U"
  /openmrs/ws/rest/v1/form
  "/openmrs/ws/rest/v1/form/$U/resource"
  /openmrs/ws/rest/v1/systemsetting/locale.allowed.list
  /openmrs/ws/rest/v1/systemsetting/visits.enabled
  "/openmrs/ws/rest/v1/patientdocuments/patientIdSticker?patientUuid=$U"
  "/openmrs/ws/rest/v1/reportingrest/downloadReport?reportRequestUuid=$U"
  "/openmrs/ws/rest/v1/stockmanagement/batchjobartifact?id=$U&download=1"
  /openmrs/ws/rest/v1/billing/bill
  /openmrs/ws/rest/v1/queue-entry
  /openmrs/ws/rest/v1/appointments/search
  /openmrs/ws/rest/v1/module
  /openmrs/ws/rest/v1/moduleaction
  /openmrs/ws/rest/v1/liberiaemr/mfl/status
  "/openmrs/ws/rest/v1/liberiaemr/remotehistory/$U"
  /openmrs/ws/rest/v1/liberiaemr/auditlog/export
  # FHIR R4.
  /openmrs/ws/fhir2/R4
  "/openmrs/ws/fhir2/R4/Patient/$U"
  "/openmrs/ws/fhir2/R4/Observation?subject:Patient=$U&_summary=data"
  "/openmrs/ws/fhir2/R4/Patient/$U/\$everything"
  "/openmrs/ws/fhir2/R4?_getpages=$U&_getpagesoffset=10"
  # Forgotten password, registration, stock documents, deploy checks.
  /openmrs/ws/liberiaemr/passwordReset/request
  /openmrs/ws/liberiaemr/passwordReset/confirm
  /openmrs/module/addresshierarchy/ajax/getOrderedAddressHierarchyLevels.form
  "/openmrs/module/addresshierarchy/ajax/getChildAddressHierarchyEntries.form?searchString=Liberia%7CMargibi"
  "/openmrs/module/addresshierarchy/ajax/getPossibleFullAddresses.form?separator=%20%3E%20&searchString=Kakata"
  /openmrs/moduleResources/stockmanagement/assets/print-logo.svg
  /openmrs/health/started
)

# --- What it does not need. The gateway answers; nothing arrives. ---
P=older.form
T=older.list
NOT_NEEDED=(
  /openmrs/admin
  /openmrs/admin/
  /openmrs/admin/index.htm
  /openmrs/index.htm
  /openmrs/login.htm
  "/openmrs/$P"
  /openmrs/older.htm
  /openmrs/older.list
  /openmrs/older.portlet
  /openmrs/older.jsp
  /openmrs/portlets/older.portlet
  /openmrs/dictionary/index.htm
  /openmrs/initialsetup
  /openmrs/scripts/older.js
  /openmrs/csrfguard
  /openmrs/dwr/engine.js
  /openmrs/ms/older
  /openmrs/ms/fhir2Servlet/Patient
  /openmrs/moduleServlet/older/older
  /openmrs/moduleResources/other/a.js
  /openmrs/moduleResources/stockmanagement/
  /openmrs/moduleResources/stockmanagement/assets/other.svg
  "/openmrs/module/older/$P"
  /openmrs/module/addresshierarchy/
  "/openmrs/module/addresshierarchy/admin/$P"
  /openmrs/module/addresshierarchy/ajax/getOrderedAddressHierarchyLevels.form/
  /openmrs/module/addresshierarchy/ajax/getOrderedAddressHierarchyLevels.form/x
  /openmrs/health
  /openmrs/health/started/
  # Under /ws/, only what is listed above.
  /openmrs/ws
  /openmrs/ws/
  "/openmrs/ws/$P"
  /openmrs/ws/admin/index.htm
  "/openmrs/ws/module/older/$P"
  /openmrs/ws/spa
  /openmrs/ws/rest
  "/openmrs/ws/rest/$P"
  /openmrs/ws/rest/v2/session
  "/openmrs/ws/rest/v1$P"
  /openmrs/ws/fhir2
  /openmrs/ws/fhir2/R3/Patient
  /openmrs/ws/fhir2/R4x
  /openmrs/ws/fhir2Servlet/Patient
  /openmrs/ws/liberiaemr/health
  /openmrs/ws/liberiaemr/passwordReset
  /openmrs/ws/liberiaemr/passwordReset/request/
  # A page address behind an address that is passed on.
  /openmrs/ws/rest/v1/older.portlet
  /openmrs/ws/rest/v1/a/b/c/d/e/older.portlet
  /openmrs/ws/rest/v1/a/older.portlet/
  /openmrs/ws/rest/v1/a/older.portlet/x
  /openmrs/ws/rest/v1/a/b/c/d/e/older.htm
  /openmrs/ws/rest/v1/a/older.field
  "/openmrs/ws/rest/v1/a/$P"
  /openmrs/ws/rest/v1/a/older.Form
  /openmrs/ws/rest/v1/a/older%2eform
  "/openmrs/ws/rest/v1/patientdocuments/$P"
  /openmrs/ws/fhir2/R4/older.htm
  # An address that is not needed, written in another way. $T has an ending that the rule for page
  # addresses leaves alone, so that these rows do not pass because of that rule.
  "/openmrs/ws/..;/$T"
  "/openmrs/ws/rest/v1/..;/..;/..;/$T"
  "/openmrs/ws/rest/v1/..;x=y/..;/..;/$T"
  "/openmrs/ws/rest/v1/..%3b/..%3B/..%3b/$T"
  "/openmrs/ws/rest/v1/%2e%2e;/%2e%2e;/%2e%2e;/$T"
  "/openmrs/ws/rest/v1/patientdocuments/..;/..;/..;/..;/$T"
  "/openmrs/ws/fhir2/R4/..;/..;/..;/$T"
  "/openmrs/ws/rest/v1/..;/..;/..;/ms/older"
  "/openmrs/ws/rest/v1/..;/..;/..;/admin/"
  "/openmrs/health/started/..;/..;/$T"
  "/openmrs/health/started;/x"
  "/openmrs/health/started;jsessionid=1"
  "/openmrs/;jsessionid=1"
  "/openmrs;/$T"
  "/openmrs/$T;jsessionid=1"
  "/openmrs/ws/rest/v1/session;jsessionid=1"
  "/openmrs/ws/rest/v1;/session"
  "/openmrs/ws/rest/v1/a/older.portlet;x"
  "/openmrs/ws/rest/v1/a/older.portlet%3bx"
  "/openmrs/ws/rest/v1/../../../$T"
  "/openmrs/ws/rest/v1/%2e%2e/%2e%2e/%2e%2e/$T"
  "/openmrs/ws/rest/v1/.%2e/%2e./..%2f$T"
  "/openmrs/ws/rest/v1/..%2f..%2f..%2f$T"
  "/openmrs/ws/rest/v1/%252e%252e/%252e%252e/%252e%252e/$T"
  "/openmrs/ws/rest/v1/..%252f..%252f$T"
  "/openmrs/ws/rest/v1/..%253b/$T"
  "/openmrs/ws/rest/v1/..%5c..%5c$T"
  "/openmrs/ws/rest/v1/..\\..\\$T"
  /openmrs/ws/rest/v1/a%0a
  /openmrs/ws/rest/v1/a/older.form%0a
  /openmrs/ws/rest/v1/a%09b
  "/openmrs/spa/../$T"
  /openmrs/spa/%2e%2e/admin/index.htm
  "//openmrs//$T"
  "/openmrs//$T"
  /openmrs///admin//index.htm
  "/openmrs/./$T"
  /openmrs/%61dmin/index.htm
  "/openmrs%2f$T"
  /openmrs/ws/rest/v1/../../%61dmin/index.htm
  "/OPENMRS/$T"
  /openmrs/WS/rest/v1/session
  /openmrs/Admin/index.htm
  "/openmrs/$T/"
  "/openmrs/$T?x=/openmrs/ws/rest/v1/"
  "/openmrs/$T?/../ws/rest/v1/session"
)

echo "== LEGACY_ADMIN_UI=false: the addresses that the system needs =="
start_gateway false
# The stub answers 302 to whatever arrives. Over HTTP/2, which the browsers use, and HTTP/1.1.
for version in --http2 --http1.1; do
  for path in "${NEEDED[@]}"; do
    expect "302 GET $path" "$path" "$version"
  done
  for method in POST PUT DELETE; do
    expect "302 $method /openmrs/ws/rest/v1/session" /openmrs/ws/rest/v1/session "$version" -X "$method"
  done
  expect "302 POST /openmrs/ws/fhir2/R4" /openmrs/ws/fhir2/R4 "$version" -X POST -d '{}'
  # Written with a dot or a second slash, a needed address arrives in its plain form.
  expect "302 GET /openmrs/ws/rest/v1/session" /openmrs/./ws//rest/v1/x/../session "$version"
  expect "302 -" /openmrs "$version"
  expect "302 -" /openmrs/ "$version"
done

echo "== LEGACY_ADMIN_UI=false: every other address =="
for version in --http2 --http1.1; do
  for path in "${NOT_NEEDED[@]}"; do
    expect "404 -" "$path" "$version"
  done
  expect "404 -" /openmrs/$P "$version" -X POST -d a=b
  expect "404 -" /openmrs/$P "$version" -H 'X-Original-URL: /openmrs/ws/rest/v1/session' -H 'X-Forwarded-Prefix: /openmrs/ws'
done
# nginx itself refuses these, before the configuration is asked.
expect "400 -" "/openmrs/ws/rest/v1/a%00" --http1.1
expect "400 -" "/../openmrs/$P" --http1.1

echo "== LEGACY_ADMIN_UI=false: the same answer for all of them, with the security headers =="
answer() { # path: the status and headers, without the date
  run_curl "https://$HOST:$HTTPS_PORT$1" | tr -d '\r' | grep -vi '^date:'
}
BLOCK="$(answer /openmrs/admin/index.htm)"
for header in "strict-transport-security: max-age=31536000; includeSubDomains" "x-content-type-options: nosniff" \
  "x-frame-options: DENY" "referrer-policy: no-referrer"; do
  if grep -qixF "$header" <<<"$BLOCK"; then PASSES=$((PASSES + 1)); else
    echo "FAIL [404]: no '$header'" >&2; FAILED=$((FAILED + 1)); fi
done
for path in "/openmrs/$P" "/openmrs/ws/..;/$P" /openmrs/ws/rest/v1/a/older.portlet /openmrs/ms/older; do
  if [[ "$(answer "$path")" == "$BLOCK" ]]; then PASSES=$((PASSES + 1)); else
    echo "FAIL [$path]: its answer differs from the one for /openmrs/admin/" >&2; FAILED=$((FAILED + 1)); fi
done

echo "== Plain HTTP passes nothing on =="
for path in /openmrs/$P /openmrs/ws/rest/v1/session; do
  got="$(run_curl "http://$HOST:$HTTP_PORT$path" | tr -d '\r' \
    | awk 'NR==1 {s=$2} tolower($1)=="location:" {l=$2} tolower($1)=="x-received:" {r=" received"} END {print s " " l r}')"
  if [[ "$got" == "301 https://$HOST$path" ]]; then PASSES=$((PASSES + 1)); else
    echo "FAIL [http $path]: got '$got'" >&2; FAILED=$((FAILED + 1)); fi
done

echo "== LEGACY_ADMIN_UI=true: every address is passed on =="
start_gateway true
for path in "${NEEDED[@]}" /openmrs/ /openmrs/admin/index.htm /openmrs/login.htm "/openmrs/$P" \
  "/openmrs/module/older/$P" /openmrs/ms/older /openmrs/initialsetup; do
  expect "302 GET $path" "$path"
done

[[ "$FAILED" -eq 0 ]] || { echo "FAIL: $FAILED address check(s) failed" >&2; exit 1; }
echo "PASS: all $PASSES address checks held"
