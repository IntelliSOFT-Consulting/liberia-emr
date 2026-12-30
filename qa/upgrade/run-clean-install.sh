#!/usr/bin/env bash
# Clean-install test: empty database -> Initializer loads all metadata -> O3 launches.
#
#   qa/upgrade/run-clean-install.sh [--version 1.0.0] [--no-frontend] [--project-name P] [--keep-stack]
#
# This is the cheaper half of the release gate. It catches broken CSVs, unresolved
# ${var.*} references and forward references between layers. It does NOT catch upgrade
# failures — see run-upgrade.sh and README.md for why that distinction matters.
#
# The images it starts must already exist locally or be pullable: this script tests a built
# distribution, it does not build one. See scripts/build/build-distribution.sh.
# LIBERIAEMR_SITE in the environment picks a site's own images, as a release publishes them;
# unset, the unsuffixed names that CI builds are used.
# --no-frontend pairs with that script's flag of the same name — every assertion below is
# about the backend, so a caller that skipped the frontend image skips starting it too.
set -euo pipefail

# Hold the machine awake for the duration. The deadline below is wall-clock, but a suspended
# host makes no progress — so an idle Mac spends the budget sleeping and the run fails on a
# timeout that says nothing about the build. Measured: a laptop left alone overnight slept
# for 2h30m of a 4h deadline and failed an import that was still advancing normally, having
# processed more rows than the passing run before it.
# Re-exec rather than backgrounding an assertion, so the whole process tree is covered.
# No-op off macOS, where caffeinate does not exist.
# Through "$BASH" rather than "$0" directly: invoked as `bash run-clean-install.sh` the
# script need not carry the execute bit, and exec'ing it as a program would then die with
# "Permission denied" — turning a convenience into a hard failure.
if [[ "${CLEAN_INSTALL_CAFFEINATED:-}" != "1" ]] && command -v caffeinate >/dev/null 2>&1; then
  export CLEAN_INSTALL_CAFFEINATED=1
  exec caffeinate -is "${BASH:-/bin/bash}" "$0" "$@"
fi

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
COMPOSE="$ROOT/distribution/compose/facility/docker-compose.yml"
ENV_FILE="$ROOT/qa/upgrade/clean-install.env"
VERSION="${LIBERIAEMR_VERSION:-1.0.0-SNAPSHOT}"
FRONTEND="true"
PROJECT_NAME="${COMPOSE_PROJECT_NAME:-}"

# --keep-stack leaves the stack, its env file and its certificates in place after a PASS, so a
# later step can test the same clean database (CI's indicator-report check, LE-336). The caller
# then owns the teardown: `docker compose -f distribution/compose/facility/docker-compose.yml
# --env-file qa/upgrade/clean-install.env [-p <project>] down -v`, and remove the env file and
# qa/upgrade/.ci-certs. A FAILED run is always torn down, as before.
KEEP_STACK="false"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --version)     VERSION="$2"; shift 2 ;;
    --no-frontend) FRONTEND="false"; shift ;;
    --project-name) PROJECT_NAME="$2"; shift 2 ;;
    --keep-stack)  KEEP_STACK="true"; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

dc() {
  docker compose -f "$COMPOSE" --env-file "$ENV_FILE" ${PROJECT_NAME:+-p "$PROJECT_NAME"} "$@"
}

PASSED="false"
cleanup() {
  if [[ "$KEEP_STACK" == "true" && "$PASSED" == "true" ]]; then
    echo "== --keep-stack: the stack is still up; tear it down with: =="
    echo "   docker compose -f $COMPOSE --env-file $ENV_FILE${PROJECT_NAME:+ -p $PROJECT_NAME} down -v"
    return
  fi
  dc down -v >/dev/null 2>&1 || true
  rm -f "$ENV_FILE"
  rm -rf "$ROOT/qa/upgrade/.ci-certs"
}
trap cleanup EXIT

# Throwaway credentials for an ephemeral test database. Not secrets: this stack is
# destroyed at the end of the run and never holds real data. Declared here rather than
# written straight into the env file because the progress query below needs the same value.
DB_ROOT_PASSWORD=ci-ephemeral-root

# The gateway mounts this directory and nginx will not start without fullchain.pem and
# privkey.pem in it — an empty directory crashloops it on 'cannot load certificate', and
# restart: unless-stopped makes that loop unbreakable. Creating the directory and no
# certificates is what this used to do, which stayed invisible only because the gateway was
# never started here. Self-signed and thrown away with the stack; a real deployment mounts
# MOH-issued material (distribution/env/facility.env.example).
#
# Kept inside the repository rather than under /tmp because Docker Desktop on macOS shares
# neither /tmp nor /private/tmp by default: a bind mount of either silently resolves to an
# empty directory inside the VM, so the certificates written here would be invisible to the
# container and nginx would fail exactly as if they had never been generated.
CERT_DIR="$ROOT/qa/upgrade/.ci-certs"
mkdir -p "$CERT_DIR"
openssl req -x509 -newkey rsa:2048 -nodes -days 1 \
  -subj "/CN=liberiaemr-ci" \
  -keyout "$CERT_DIR/privkey.pem" \
  -out    "$CERT_DIR/fullchain.pem" >/dev/null 2>&1 \
  || { echo "FAIL: could not generate the CI certificate (is openssl installed?)" >&2; exit 1; }

cat > "$ENV_FILE" <<ENV
REGISTRY=${REGISTRY:-ghcr.io/intellisoft-consulting}
LIBERIAEMR_SITE=${LIBERIAEMR_SITE:-}
LIBERIAEMR_VERSION=${VERSION}
FACILITY_CODE=careysburg
MYSQL_DATABASE=openmrs
MYSQL_USER=openmrs
MYSQL_PASSWORD=ci-ephemeral
MYSQL_ROOT_PASSWORD=${DB_ROOT_PASSWORD}
# LE-367: without it the reporting ETL has no database user and logs a login failure.
ETL_DB_PASSWORD=ci-ephemeral-etl
OMRS_CREATE_TABLES=true
BACKEND_HEAP=2g
TLS_CERT_DIR=${CERT_DIR}
ENV
echo "== starting a clean stack at ${VERSION} =="
dc up -d db backend

echo "== waiting for the backend to report started =="
# Initializer logs a rejected row and carries on, so a boot that completes is NOT by itself
# evidence that the metadata applied — the log assertion further down is what decides that.
#
# A CLEAN install pays for the whole OCL import in one boot — every concept and every
# mapping in the dictionary, against an empty database. That is minutes for the curated
# subset this distribution is supposed to ship (see the ocl/ README: "Do not load all of
# CIEL"), but well over an hour if the full CIEL export is in the tree instead. The old
# 15-minute deadline could not cover either case with any margin, and it failed in the way
# that reads as a broken build rather than a slow one: the trap tore the stack down, so the
# logs that would have shown a healthy import in progress were gone before anyone saw them.
# Override for a machine or a dictionary that needs longer still.
# "could not be found in database" is ambiguous in the one way that decides the fix, and no
# log can settle it: the concept may never have been created at all (its own row failed, or
# the file defining it never loaded), or it may exist and simply not have been there YET when
# the referencing row was read — a load-order problem between two CSVs. Those need opposite
# fixes, so ask the database which one it is.
#
# A function because a rejected row can end the run by either of two paths — the early bail
# below, which fires the moment the failure reaches the backend log, or the assertions after
# a successful start — and which one wins is a race between the loader and the health check.
# The first version of this lived only in the second path and printed nothing on the run that
# happened to take the first.
#
# Best-effort throughout, and never allowed to change the exit path: the FAIL has already
# been decided by every caller.
probe_missing_uuids() {
  local log="$1" missing in_list
  missing="$(grep -oE "The object identified by '[0-9a-fA-F-]{36}'" <<<"$log" \
             | grep -oE "[0-9a-fA-F-]{36}" | sort -u || true)"
  [[ -n "$missing" ]] || return 0
  echo >&2
  echo "  are the unresolved UUIDs in the database at the END of the run?" >&2
  echo "  (present => load order between CSVs; absent => never created)" >&2
  in_list="$(sed "s/^/'/; s/$/'/" <<<"$missing" | paste -sd, -)"
  # Through dc(), not a raw `docker compose`: dc() carries -p "$PROJECT_NAME", and without it
  # this query addresses a different compose project than the stack under test — returning
  # nothing, and reporting every UUID as absent when they may well be present. That is the
  # exact distinction the probe exists to draw, so getting it wrong here is worse than useless.
  dc exec -T db \
    mariadb -uroot -p"$DB_ROOT_PASSWORD" -t -e \
    "select c.uuid, n.name, c.retired
       from openmrs.concept c
       left join openmrs.concept_name n
         on n.concept_id = c.concept_id and n.concept_name_type = 'FULLY_SPECIFIED'
      where c.uuid in ($in_list);" >&2 2>/dev/null \
    || echo "  (could not query the concept table)" >&2
  echo "  any UUID above that prints no row does not exist in the database." >&2
  # ListParser aborts a list on its FIRST unresolved member, so these are the first missing
  # answer of each rejected row, not all of them: fixing one can reveal the next.
}

TIMEOUT="${CLEAN_INSTALL_TIMEOUT:-5400}"
deadline=$(( SECONDS + TIMEOUT ))
until dc exec -T backend \
        curl -fs http://localhost:8080/openmrs/health/started >/dev/null 2>&1; do
  if (( SECONDS > deadline )); then
    echo "FAIL: backend did not start within $(( TIMEOUT / 60 )) minutes" >&2
    echo "  This is a deadline, not a diagnosis. Before treating it as a hang, check the" >&2
    echo "  progress lines above: if the OCL item count was still climbing, the import was" >&2
    echo "  healthy and only needed longer (CLEAN_INSTALL_TIMEOUT raises the budget)." >&2
    echo "  A suspended host burns wall-clock without doing work; this script holds macOS" >&2
    echo "  awake, but a VM or CI runner that suspends will fail here for the same reason." >&2
    dc exec -T db \
      mariadb -uroot -p"$DB_ROOT_PASSWORD" -N -e \
      'select concat("concepts: ", count(*),
                     ", OCL items: ", (select count(*) from openmrs.openconceptlab_item))
         from openmrs.concept;' >&2 2>/dev/null || true
    dc logs --tail 200 backend >&2
    exit 1
  fi
  # A metadata failure does not stop the backend, so this would otherwise wait out the whole
  # deadline before reporting something already decided in the first minutes. Bail as soon as
  # the failure is in the log. Matched on Initializer's own loader rather than 'error'
  # anywhere, because the boot legitimately logs unrelated errors (a Tomcat filter warning,
  # a Liquibase notice) that say nothing about whether the configuration applied.
  if dc logs backend 2>/dev/null \
       | grep -qE 'could not be constructed or saved|Unable to start OpenMRS'; then
    echo "FAIL: Initializer could not apply the configuration" >&2
    backend_log="$(dc logs backend 2>/dev/null || true)"
    grep -A6 'could not be constructed or saved' <<<"$backend_log" | head -60 >&2
    probe_missing_uuids "$backend_log"
    exit 1
  fi

  # Silence for an hour is indistinguishable from a hang, and the import itself logs
  # nothing per concept — so report the row count that is actually moving.
  #
  # This must not be able to fail the run. For the first minutes of a CLEAN install the
  # concept table does not exist yet, so mariadb exits non-zero; under `set -euo pipefail`
  # that killed the script silently, one iteration in — the gate died on exactly the case it
  # exists to test. Keep the query out of the exit-status path entirely.
  # Report OCL items alongside concepts. The concept count alone is misleading: it reaches
  # its final value early and then sits flat for over an hour while the 300,000 mappings
  # import, which reads as a hang and is not one. The item count keeps moving throughout.
  loaded=""
  if query_out="$(dc exec -T db \
       mariadb -uroot -p"$DB_ROOT_PASSWORD" -N -e \
       'select concat(count(*), " concepts, ",
                      (select count(*) from openmrs.openconceptlab_item), " OCL items, ",
                      (select count(*) from openmrs.openconceptlab_item where state = 4),
                      " errored")
          from openmrs.concept;' 2>/dev/null)"; then
    loaded="$(printf '%s' "$query_out" | tr -s '[:space:]' ' ' | sed 's/^ *//;s/ *$//')"
  fi
  echo "   ${SECONDS}s elapsed — ${loaded:-(schema not created yet)}"
  sleep 30
done

echo "== asserting Initializer completed without error =="
logs="$(dc logs backend)"

# A reachable backend does NOT mean the metadata applied. Initializer logs a rejected row
# and moves on, and its module failing to start does not stop the web application, so
# OpenMRS answers /health/started with 200 while whole CSVs sit rejected — measured at 410
# failed rows on a healthy instance. Assert on Initializer's dedicated log instead, which it
# writes to the app data directory. That log is NOT complete when the backend reports
# started — see the wait below.
#
# The pattern this replaces, 'initializer.*(error|failed|exception)', matched NONE of those
# 410: the failures read 'ERROR - BaseCsvLoader ... could not be constructed or saved',
# where the word Initializer never precedes the word error on the line.
#
# Sound HERE because the stack is always created fresh: the log lives on the openmrs-data
# volume, which cleanup() destroys with `down -v`, so it can only describe this run. Do NOT
# lift this assertion into a test that RESTARTS a backend — Initializer was observed leaving
# the file untouched on a restart (mtime and line count unchanged) while still applying
# changed files, so there the log describes the first boot and a stale pass looks green.
# A started backend does NOT mean Initializer has finished. OpenMRS answers
# /health/started once the web application is up, while module startup — and the whole OCL
# import inside it — continues on a daemon thread. Reading the log at that moment caught it
# before it existed at all ("Initializer wrote no log"), on a run whose concept and OCL item
# counts were still visibly climbing. Earlier runs only passed this because the import
# happened to finish first; growing the dictionary changed the timing and exposed it.
#
# So wait for the log to appear AND stop growing, rather than assuming either.
# Wait for Initializer to FINISH, which is not the same as the backend being up: OpenMRS
# answers /health/started once the web application is running, while module startup — and
# the whole OCL import inside it — continues on a daemon thread. Reading the log at that
# moment caught it before Initializer had written anything.
#
# Do NOT wait on the log growing. On a clean run Initializer writes NOTHING to
# initializer.log — the file is created and stays 0 bytes, because it only receives the
# rejection reports. Waiting for it to "settle at a non-zero size" therefore times out on
# exactly the runs that should pass. Measured: a fully clean install leaves a 0-byte log,
# 18 completed OCL imports and every domain applied.
#
# Wait on the work instead: every OCL import finished, and a late Initializer domain has
# produced rows. Order frequencies are loaded well after concepts, so their presence means
# the CSV domains are done.
echo "   waiting for Initializer to finish applying metadata"
iniz_deadline=$(( SECONDS + 3600 ))
while true; do
  state=""
  if state_out="$(dc exec -T db \
       mariadb -uroot -p"$DB_ROOT_PASSWORD" -N -e \
       'select concat((select count(*) from openmrs.openconceptlab_import where local_date_stopped is null),
                      ":", (select count(*) from openmrs.order_frequency));' 2>/dev/null)"; then
    state="$(printf '%s' "$state_out" | tr -d '[:space:]')"
  fi
  running="${state%%:*}"
  freqs="${state##*:}"
  if [[ "$running" == "0" && "$freqs" =~ ^[0-9]+$ && "$freqs" -gt 0 ]]; then
    echo "   Initializer finished (no import running, ${freqs} order frequencies loaded)"
    break
  fi
  if (( SECONDS > iniz_deadline )); then
    echo "FAIL: Initializer did not finish within 60 minutes" >&2
    echo "  imports still running: ${running:-?}, order frequencies: ${freqs:-0}" >&2
    dc logs --tail 60 backend >&2
    exit 1
  fi
  sleep 20
done

iniz_log="$(dc exec -T backend \
  cat /openmrs/data/initializer.log 2>/dev/null || true)"

# An EMPTY log is a pass, not a failure. This used to read "no log means it did not run",
# which was true only while every run still had rejections to report — the moment the
# content came clean, success started failing the gate. What actually proves Initializer ran
# is metadata in the database that nothing else creates, so assert that directly.
echo "== asserting Initializer applied its metadata =="
# Each class by the UUID content-common declares: a class with the right name under another UUID
# is a content failure too.
CLASS_VARS="$ROOT/content-packages/content-common/configuration/variables.properties"
class_uuid() { sed -n "s/^var\.conceptclass\.$1\.uuid=//p" "$CLASS_VARS" | tr -d '[:space:]'; }
sentinels="$(dc exec -T db \
  mariadb -uroot -p"$DB_ROOT_PASSWORD" -N -e \
  'select concat((select count(*) from openmrs.order_frequency), " ",
                 (select count(*) from openmrs.location_tag_map), " ",
                 (select count(*) from openmrs.program));' 2>/dev/null || true)"
read -r n_freq n_tagmap n_prog <<<"$(printf '%s' "$sentinels" | tr -s '[:space:]' ' ')"
for probe in "order frequencies:${n_freq:-0}" "location tag maps:${n_tagmap:-0}" \
             "programs:${n_prog:-0}"; do
  if [[ "${probe##*:}" == "0" ]]; then
    echo "FAIL: Initializer applied no ${probe%%:*} — it did not run, or its CSVs were rejected wholesale" >&2
    echo "  sentinels (freq tagmap prog): ${sentinels:-<none>}" >&2
    exit 1
  fi
done
classes="$(dc exec -T db \
  mariadb -uroot -p"$DB_ROOT_PASSWORD" -N -e \
  'select uuid, name from openmrs.concept_class;' 2>/dev/null || true)"
missing_class=0
for name in Program Workflow State; do
  uuid="$(class_uuid "$(tr '[:upper:]' '[:lower:]' <<<"$name")")"
  if [[ -z "$uuid" ]]; then
    echo "FAIL: no UUID for the $name concept class in ${CLASS_VARS#"$ROOT"/}" >&2
    missing_class=1
  elif ! grep -qi "^${uuid}[[:space:]]" <<<"$classes"; then
    echo "FAIL: Initializer applied no $name concept class (expected uuid $uuid)" >&2
    other="$(awk -F'\t' -v n="$name" '$2 == n { print $1 }' <<<"$classes")"
    [[ -z "$other" ]] || echo "  a class named $name exists under another uuid: $other" >&2
    missing_class=1
  fi
done
(( missing_class == 0 )) || exit 1
echo "   ${n_freq} order frequencies, ${n_tagmap} location tag maps, ${n_prog} programs, and the Program, Workflow and State concept classes"
if grep -q 'ERROR' <<<"$iniz_log"; then
  echo "FAIL: Initializer rejected metadata" >&2

  # Keep the whole log. cleanup() destroys the volume it lives on, so without this the only
  # record of WHY the run failed is the excerpt below — and an Initializer rejection prints a
  # full ASCII table per row, so 40 lines is often a single failure. Diagnosing the rest then
  # costs another full install.
  if cp_out="$(dc exec -T backend \
       cat /openmrs/data/initializer.log 2>/dev/null)"; then
    printf '%s\n' "$cp_out" > "$ROOT/qa/upgrade/initializer-failure.log"
    echo "  full log saved to qa/upgrade/initializer-failure.log" >&2
  fi

  # Per-file totals first: this is the shape of the failure, and it is what the ASCII tables
  # bury. Initializer prints one of these summaries per rejected CSV.
  echo "  $(grep -c 'ERROR' <<<"$iniz_log") error lines" >&2
  summary="$(grep -oE "[^ ]+\.csv \('[a-z]+' domain\) was processed and [0-9]+ out of [0-9]+ entities were not saved" <<<"$iniz_log" | sort -u || true)"
  [[ -n "$summary" ]] && { echo "  rejected files:" >&2; sed 's/^/      /' <<<"$summary" >&2; }
  causes="$(grep -oE '(java\.lang\.[A-Za-z]+|org\.(openmrs|hibernate)[a-zA-Z.]*)(Exception|Error): [^|]*' <<<"$iniz_log" | sed 's/ for line:.*//' | sort | uniq -c | sort -rn || true)"
  [[ -n "$causes" ]] && { echo "  distinct causes:" >&2; sed 's/^/      /' <<<"$causes" >&2; }

  echo "  first failures:" >&2
  # `|| true` on the whole pipeline: head exits after 40 lines and SIGPIPEs grep, which under
  # `set -euo pipefail` aborted the script with 141 before it could reach its own `exit 1`.
  # A diagnostic must never decide the exit status of the thing it is diagnosing.
  { grep -A6 'ERROR' <<<"$iniz_log" | head -40 >&2; } || true

  probe_missing_uuids "$iniz_log"

  # An OCL failure arrives here as the single word-pair "Errors found" and nothing else:
  # openconceptlab's ImportServiceImpl.failImport() marks the whole import failed on any
  # item error, with that message and no detail, and Initializer's OpenConceptLabLoader
  # rethrows it verbatim. Naming neither the export nor the item, it is unactionable — it
  # cost a decompile of two modules to trace the first time. The detail is in the database,
  # so print it. Best-effort, and never allowed to change the exit path: the FAIL above has
  # already been decided.
  if grep -q 'Errors found' <<<"$iniz_log"; then
    echo >&2
    echo "  'Errors found' is an OCL import failure. Failed items:" >&2
    dc exec -T db \
      mariadb -uroot -p"$DB_ROOT_PASSWORD" -t -e \
      'select i.type, left(i.url, 60) as url, left(i.error_message, 90) as error
         from openmrs.openconceptlab_item i
        where i.state = 4
        limit 20;' >&2 2>/dev/null || echo "  (could not query the import items)" >&2
  fi
  exit 1
fi

echo "== asserting no unresolved \${var.*} placeholders reached the database =="
# Both streams: an unsubstituted token can surface in a rejected row (Initializer's log) or
# in a value that loaded verbatim (the console log).
if grep -q '\${var\.' <<<"$logs" || grep -q '\${var\.' <<<"$iniz_log"; then
  echo "FAIL: unresolved variable placeholder in loaded metadata" >&2
  printf '%s\n%s\n' "$logs" "$iniz_log" | grep '\${var\.' | head -10 >&2
  exit 1
fi

if [[ "$FRONTEND" == "true" ]]; then
  echo "== starting the frontend and the gateway =="
  dc up -d frontend gateway

  # The gateway is the only way anyone actually reaches this stack, and it fails CLOSED on a
  # bad certificate mount or a proxy_pass naming a service that is not there. Leaving it out
  # of the gate meant a release could ship an edge that crashlooped on first boot.
  # Probed from inside the network, over the compose service name, so the assertion does not
  # depend on host ports 80/443 being free. -k because the CI certificate is self-signed.
  echo "== asserting the gateway serves the SPA and the API =="
  gw_deadline=$(( SECONDS + 120 ))
  until dc exec -T backend \
          curl -fsk -o /dev/null https://gateway/openmrs/spa/ 2>/dev/null; do
    if (( SECONDS > gw_deadline )); then
      echo "FAIL: gateway did not serve /openmrs/spa/ within 2 minutes" >&2
      dc logs --tail 40 gateway >&2
      exit 1
    fi
    sleep 5
  done

  # Plain HTTP must redirect rather than serve: TLS is contractual for this deployment.
  # Same rule as the progress query above: a non-zero exec must not kill the run before the
  # assertion below can report what actually happened.
  code=""
  if code_out="$(dc exec -T backend \
       curl -s -o /dev/null -w '%{http_code}' http://gateway/ 2>/dev/null)"; then
    code="$(printf '%s' "$code_out" | tr -d '[:space:]')"
  fi
  if [[ "$code" != "301" ]]; then
    echo "FAIL: gateway answered plain HTTP with ${code}, expected a 301 redirect to TLS" >&2
    exit 1
  fi
else
  echo "== frontend and gateway == SKIPPED (--no-frontend)"
fi

PASSED="true"
echo
echo "clean install passed at ${VERSION}"
