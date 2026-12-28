#!/usr/bin/env bash
# Smoke check on a running stack (LE-381): a logged-out request must never be redirected to
# http://, which central does not serve.
#
#   qa/gateway/check-login-redirect.sh --base-url https://<host> --admin-ui on|off [--wait <seconds>]
#
# --admin-ui says how the stack was started. on (LEGACY_ADMIN_UI=true, dev and staging): the
# admin page must redirect to https on the same host. off (the default, and production): the
# gateway must answer 404 for it, and no redirect from /openmrs/ may start with http://.
# --wait allows for a backend that is still starting. Read-only; needs curl.
set -euo pipefail

BASE_URL=""
ADMIN_UI=""
WAIT=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --base-url) BASE_URL="${2%/}"; shift 2 ;;
    --admin-ui) ADMIN_UI="$2"; shift 2 ;;
    --wait)     WAIT="$2"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
[[ "$BASE_URL" == https://* && "$ADMIN_UI" =~ ^(on|off)$ ]] \
  || { echo "--base-url https://<host> and --admin-ui on|off are required" >&2; exit 2; }

# Before the backend has started, its answers say nothing about redirects.
deadline=$((SECONDS + WAIT))
until curl -fsk --max-time 20 -o /dev/null "$BASE_URL/openmrs/health/started"; do
  (( SECONDS < deadline )) || { echo "FAIL: the backend did not start within ${WAIT}s" >&2; exit 1; }
  sleep 10
done

request() { # path: sets CODE and LOCATION, exactly as sent
  local headers
  CODE="" LOCATION=""
  headers="$(curl -sk --max-time 30 -o /dev/null -D - "$BASE_URL$1" | tr -d '\r')" \
    || { WHY="$1 gave no answer"; return 1; }
  CODE="$(awk 'NR==1 {print $2}' <<<"$headers")"
  LOCATION="$(awk 'tolower($1)=="location:" {print $2}' <<<"$headers")"
  echo "$1 -> $CODE ${LOCATION:-(no redirect)}"
}

# A redirect to a path on the same host ("/openmrs/login.htm") keeps https. "//host/" does not.
check() { # sets WHY when it fails
  request /openmrs/admin/index.htm || return 1
  if [[ "$ADMIN_UI" == on ]]; then
    [[ "$CODE" == 30? && ( "$LOCATION" == "$BASE_URL"/* || "$LOCATION" =~ ^/([^/]|$) ) ]] \
      || { WHY="expected a redirect to $BASE_URL/"; return 1; }
  else
    [[ "$CODE" == 404 && -z "$LOCATION" ]] \
      || { WHY="expected the gateway's 404, with no redirect"; return 1; }
  fi
  request /openmrs/ || return 1
  [[ "$LOCATION" != http://* ]] || { WHY="redirected to plain http"; return 1; }
}

# The first page after a restart can be slow or fail once, and a failure here rolls a server back.
for attempt in 1 2 3 4; do
  if check; then
    echo "ok: no redirect leaves https"
    exit 0
  fi
  echo "attempt $attempt of 4: $WHY" >&2
  (( attempt == 4 )) || sleep "${RETRY_DELAY:-20}"
done
echo "FAIL: $WHY" >&2
exit 1
