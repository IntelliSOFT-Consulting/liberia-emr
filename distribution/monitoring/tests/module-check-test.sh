#!/bin/sh
# Unit test for module-check.sh: a fake curl stands in for the server, and each step checks what
# the check reports.
#
#   distribution/monitoring/tests/module-check-test.sh [path/to/module-check.sh]
set -eu

CHECK="${1:-$(dirname "$0")/../module-check.sh}"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
mkdir -p "$WORK/bin"

# The fake server: files hold what the module, the start check, REST and FHIR answer. Without its file an address
# does not answer at all.
cat > "$WORK/bin/curl" <<EOF
#!/bin/sh
for url; do :; done
case "\$url" in
  */ws/liberiaemr/health) f=health ;;
  */health/started) f=started ;;
  */ws/rest/v1/session) f=rest ;;
  */ws/fhir2/R4/metadata) f=fhir ;;
  *) echo "unexpected address \$url" >&2; exit 3 ;;
esac
[ -f "$WORK/\$f" ] || { case "\$f" in health) printf ' 000' ;; *) printf 000 ;; esac; exit 7; }
cat "$WORK/\$f"
EOF
chmod +x "$WORK/bin/curl"

run() { PATH="$WORK/bin:$PATH" WORK_DIR="$WORK/state" sh "$CHECK" "$@" 2>> "$WORK/log"; }
metric() { run --once | sed -n "s/^$1 //p"; }
status() { run --status > /dev/null && echo healthy || echo unhealthy; }
server() { # module rest fhir [started]; "-" for no answer
  for pair in "health:$1" "rest:$2" "fhir:$3" "started:${4:-200}"; do
    if [ "${pair#*:}" = - ]; then rm -f "$WORK/${pair%%:*}"; else printf '%s' "${pair#*:}" > "$WORK/${pair%%:*}"; fi
  done
}
check() { # description expected actual
  if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: expected '$2', got '$3'" >&2; exit 1; fi
}
logged() { grep -c "$1" "$WORK/log" || true; }
R=liberiaemr_module_running
UP='{"status":"UP"} 200'
DOWN='{"status":"DOWN"} 503'

check "before the first check the container is not unhealthy" healthy "$(status)"
server - - - -
check "a server that is starting has no result" "" "$(metric $R)"
for _ in 1 2 3 4 5 6; do run --once > /dev/null; done
check "however long it takes" "" "$(metric $R)"
check "and the container is not unhealthy" healthy "$(status)"
sed -i.bak "s/^unanswered=.*/unanswered=$(($(date -u +%s) - 3000))/" "$WORK/state/state"
waited="$(metric liberiaemr_module_check_unanswered_seconds)"
if [ "$waited" -lt 3000 ] || [ "$waited" -ge 3010 ]; then echo "FAIL the wait counts up: $waited" >&2; exit 1; fi
echo "ok   the wait counts up ($waited s)"
server ' 503' 503 503 503
check "a server that answers 503 to everything is still starting" "" "$(metric $R)"

server ' 404' 200 200 503
check "so is one that says it has not started" "" "$(metric $R)"; run --once > /dev/null; run --once > /dev/null
check "at every check" "" "$(metric $R)"

server "$UP" 200 200
check "UP is a result at once" 1 "$(metric $R)"
check "the wait is over" 0 "$(metric liberiaemr_module_check_unanswered_seconds)"
check "the log says so" 1 "$(logged 'OK: ')"

server "$DOWN" 200 200
check "one miss changes nothing" 1 "$(metric $R)"
check "nor do two" 1 "$(metric $R)"
server "$UP" 200 200
check "an UP in between starts the count again" 1 "$(metric $R)"
server "$DOWN" 200 200
run --once > /dev/null; run --once > /dev/null
check "three in a row are a failure" 0 "$(metric $R)"
check "the container is unhealthy" unhealthy "$(status)"
run --once > /dev/null
check "the log says it once" 1 "$(logged 'ERROR: ')"

server - - - -
check "a restart does not clear it" 0 "$(metric $R)"
server "$UP" 200 200
check "an UP does" 1 "$(metric $R)"
check "the container is healthy again" healthy "$(status)"

for answer in '<html>UP</html> 200' '{"status":"UP"} 503' ' 200' ' 404' ' 302'; do
  rm -rf "$WORK/state"
  server "$answer" 200 -
  run --once > /dev/null; run --once > /dev/null
  check "'$answer' is not UP" 0 "$(metric $R)"
done
rm -rf "$WORK/state"
server ' 404' 404 200
run --once > /dev/null; run --once > /dev/null
check "a server that answers only FHIR is judged too" 0 "$(metric $R)"

sed -i.bak "s/^last_run=.*/last_run=1/" "$WORK/state/state"
check "a check that has stopped is unhealthy" unhealthy "$(status)"

echo "PASS: module check"
