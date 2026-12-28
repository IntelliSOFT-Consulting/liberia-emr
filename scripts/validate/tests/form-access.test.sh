#!/usr/bin/env bash
# Tests for scripts/validate/form-access.sh.
#
#   scripts/validate/tests/form-access.test.sh
#
# Each case makes one mistake in a copy of the real files. The check must fail and name it.
# The copy has no git history, so the released forms are not part of these cases.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"
MAIN=modules/liberiaemr/api/src/main
JAVA="$MAIN/java/org/openmrs/module/liberiaemr/moduleaccess/ModuleRecordClassifier.java"
UUIDS="$MAIN/resources/liberiaemr-uuids.properties"
MCH=content-packages/content-liberia-mch/configuration/variables.properties
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
passed=0 failed=0

(cd "$ROOT" && tar cf - "$JAVA" "$UUIDS" content-packages/*/configuration/variables.properties \
  content-packages/*/configuration/backend_configuration/{ampathforms,encountertypes}) 2>/dev/null \
  | { mkdir "$work/clean"; tar xf - -C "$work/clean"; }

check() { # name, expected text ("" = must pass), file, sed expression
  local copy="$work/case" out status=0
  rm -rf "$copy"; cp -r "$work/clean" "$copy"
  if [[ -n "${3:-}" ]]; then
    sed -i -E "$4" "$copy/$3"
    ! cmp -s "$copy/$3" "$work/clean/$3" || { echo "FAIL $1: the mistake was not made"; failed=$((failed + 1)); return; }
  fi
  out="$(FORM_ACCESS_ROOT="$copy" "$HERE/../form-access.sh" 2>&1)" || status=$?
  if { [[ -z "$2" && $status == 0 ]]; } || { [[ -n "$2" && $status != 0 && "$out" == *"$2"* ]]; }; then
    echo "ok   $1"; passed=$((passed + 1))
  else
    echo "FAIL $1 (exit $status)"; printf '%s\n' "$out"; failed=$((failed + 1))
  fi
}

check "the real files pass" ""
check "a rule is missing" "var.form.anc-initial.uuid" "$JAVA" '/"anc-initial", "anc-initial"\)/d'
check "a rule is missing, but its name is still an encounter type" "var.form.tb-screening.uuid" "$JAVA" \
  '/form\(ModuleAccess.TB_SCREENING/d'
check "a rule is commented out" "var.form.pnc-visit.uuid" "$JAVA" 's#^(\s*)(form\(.*"pnc-visit")#\1// \2#'
check "a rule names the wrong module" "anc-initial is PNC" "$JAVA" 's/ANC, "anc-initial", /PNC, "anc-initial", /'
check "a rule names the wrong encounter type" "but the form uses" "$JAVA" \
  's/(GENERAL_CONSULTATION, "opd-consultation", )"consultation"/\1"nutrition-admission"/'
check "an inpatient form is missing from its loop" "var.form.ward-round-note.uuid" "$JAVA" 's/"ward-round-note", //'
check "the inpatient loop names the wrong encounter type" "discharge-summary is" "$JAVA" \
  's/uuid\("encountertypes.inpatient-note"\)/uuid("encountertypes.lab-results")/'
check "a rule is listed twice" "listed twice" "$JAVA" 's/^(\s*form\(.*"pnc-visit".*)$/\1 \1/'
check "a UUID is missing from the module" "is not in liberiaemr-uuids.properties" "$UUIDS" '/^var.form.pnc-visit.uuid/d'
check "a frozen version is not listed" "var.form.new-form.v1-0.uuid" "$MCH" \
  '$a var.form.new-form.v1-0.uuid=11111111-1111-3111-8111-111111111111'
check "a call that cannot be read" "Update this script" "$JAVA" 's/"pnc-visit", "mch-pnc"/"pnc-visit", PNC_TYPE/'

echo "$passed passed, $failed failed"
[[ $failed == 0 ]]
