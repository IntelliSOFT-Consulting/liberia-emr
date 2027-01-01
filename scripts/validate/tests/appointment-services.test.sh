#!/usr/bin/env bash
# Tests for scripts/validate/appointment-services.sh (LE-16).
#
#   scripts/validate/tests/appointment-services.test.sh
#
# Each case changes a copy of the content and says whether the check should pass.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
passed=0; failed=0

NAT=content-packages/content-liberia-national/configuration/backend_configuration
MCH=content-packages/content-liberia-mch/configuration/backend_configuration
GP=$NAT/globalproperties/gp-appointment-services.xml
DEFINITIONS=$NAT/appointmentservicedefinitions/service_definitions-national.csv
ANC=var.encountertype.anc-initial.uuid

sedi() { local file="${!#}"; sed -i.bak "$@" && rm -f "$file.bak"; }

check() {  # check <pass|fail> <name> <edit> [expected message]
  local want="$1" name="$2" edit="$3" message="${4:-}" got=pass out
  rm -rf "$work/repo"; mkdir -p "$work/repo"
  (cd "$ROOT" && find content-packages -name target -prune -o -type f \
      \( -name variables.properties -o -path '*/globalproperties/*' -o -path '*/encountertypes/*' \
         -o -path '*/appointmentservicedefinitions/*' -o -path '*/ampathforms/*' \) -print0 \
    | tar --null -T - -cf -) | tar -xf - -C "$work/repo"
  (cd "$work/repo" && eval "$edit")
  out="$("$ROOT/scripts/validate/appointment-services.sh" --root "$work/repo" 2>&1)" || got=fail
  if [[ "$got" == "$want" && "$out" == *"$message"* ]]; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1)); echo "FAILED: $name (wanted $want, got $got)"; echo "$out"
  fi
}

check pass unchanged ':' 'ANC Initial Visit: Antenatal Care'
check fail setting-missing       "rm $GP" 'must be set once, found 0'
check fail setting-twice         "cp $GP $NAT/globalproperties/gp-again.xml" 'must be set once, found 2'
check fail not-json              "sedi 's/<value>{/<value>/' $GP" 'must be a JSON object'
check fail named-twice           "sedi 's/var.encountertype.anc-followup.uuid/$ANC/' $GP" 'twice'
check fail unknown-encounter     "sedi 's/$ANC/var.encountertype.nothing.uuid/' $GP" 'is not an active encounter type'
check fail retired-encounter     "sedi 's/^\(\${$ANC}\),,/\1,TRUE,/' $MCH/encountertypes/*.csv" 'is not an active encounter type'
check fail unknown-service       "sedi 's/definitions.antenatal-care.uuid/definitions.nothing.uuid/' $GP" 'is not an active appointment service'
check fail retired-service       "sedi 's/^\(\${var.appointmentservicedefinitions.antenatal-care.uuid}\),,/\1,TRUE,/' $DEFINITIONS" 'is not an active appointment service'
check fail sensitive-mapped      "sedi 's/$ANC/var.encountertype.cancer-screening.uuid/' $GP" 'must stay on the default service'
check fail family-planning-mapped "sedi 's/$ANC/var.encountertype.mch-family-planning.uuid/' $GP" 'Family Planning Visit is listed in this script'
check fail form-without-date     "sedi 's/$ANC/var.encountertype.mch-pnc.uuid/' $GP" 'no published form of Postnatal Visit'
check fail form-not-decided      "sedi 's/\"\${$ANC}\":\"[^\"]*\",//' $GP" 'decide which service ANC Initial Visit books'

echo "appointment-services: $passed passed, $failed failed"
[[ $failed -eq 0 ]]
