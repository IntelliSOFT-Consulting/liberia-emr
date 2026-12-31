#!/usr/bin/env bash
# Tests for scripts/validate/lab-catalogue.sh (LE-30).
#
#   scripts/validate/tests/lab-catalogue.test.sh [--ocl <dir of OCL export zips>]
#
# Each case breaks a copy of the content one way and expects the check to fail. The cases that
# need the exports run only with --ocl.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
OCL=""
[[ "${1:-}" == "--ocl" ]] && OCL="$2"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
passed=0; failed=0

LAB=content-packages/content-liberia-lab/configuration
CSV=$LAB/backend_configuration/concepts/lab_convsets-lab.csv
VARS=$LAB/variables.properties
CONF=$LAB/frontend_configuration/config-lab.json
SCREEN=content-packages/content-liberia-national/configuration/backend_configuration/concepts/cancer_screening-national.csv

sedi() { local file="${!#}"; sed -i.bak "$@" && rm -f "$file.bak"; }

check() {  # check <pass|fail> <name> <edit> <expected message>
  local want="$1" name="$2" edit="$3" message="${4:-}" got=pass out
  rm -rf "$work/repo"
  for p in common liberia-national liberia-mch liberia-lab; do
    mkdir -p "$work/repo/content-packages/content-$p/configuration"
    cp "$ROOT/content-packages/content-$p/configuration/variables.properties" \
       "$work/repo/content-packages/content-$p/configuration/"
  done
  cp -R "$ROOT/$LAB/." "$work/repo/$LAB/"
  mkdir -p "$work/repo/$(dirname "$SCREEN")"
  cp "$ROOT/$(dirname "$SCREEN")/"*.csv "$work/repo/$(dirname "$SCREEN")/"
  (cd "$work/repo" && eval "$edit")
  out="$("$ROOT/scripts/validate/lab-catalogue.sh" --root "$work/repo" ${OCL:+--ocl "$OCL"} 2>&1)" || got=fail
  if [[ "$got" == "$want" && "$out" == *"$message"* ]]; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1)); echo "FAILED: $name (wanted $want, got $got)"; echo "$out"
  fi
}

check pass unchanged ':'
check fail undeclared-member     "sedi '/^var.concept.ciel.299.uuid=/d' $VARS" 'not declared'
check fail literal-member        "sedi 's/\${var.concept.ciel.299.uuid}/299AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/' $CSV" 'not a ${var.*} reference'
check fail member-twice          "sedi 's/\${var.concept.ciel.299.uuid}/\${var.concept.ciel.32.uuid}/' $CSV" 'listed twice'
check fail indicator-test-lost   "sedi '/test-catalogue/s/;\${var.concept.ciel.1643.uuid}//' $CSV" 'CIEL 1643 feeds an indicator'
check fail config-names-no-set   "sedi 's/lab.urine-stool-results/lab.urine/' $CONF" 'is not a set'
check fail local-test-no-row     "sedi '/cancer-screening-hpv-test.uuid},,/d' $SCREEN" 'no row in a concepts/ CSV'
check fail local-test-wrong-class "sedi '/cancer-screening-hpv-test.uuid},,/s/,Test,Coded,/,Procedure,Coded,/' $SCREEN" 'class Procedure is not orderable'
check fail local-test-no-answers "sedi '/cancer-screening-hpv-test.uuid},,/s/,Test,Coded,[^,]*,/,Test,Coded,,/' $SCREEN" 'with no answers'
check fail local-test-loads-late "sedi '1s/_order:1900/_order:3100/' $SCREEN" 'does not load before'
check fail local-test-not-in-viewer "sedi '/cervical-screening-results/s/;\${var.concept.national.cancer-screening-hpv-test.uuid}//' $CSV" 'in no results group'
if [[ -n "$OCL" ]]; then
  check fail unknown-concept     "sedi 's/^var.concept.ciel.299.uuid=.*/var.concept.ciel.299.uuid=11111111-1111-4111-8111-111111111111/' $VARS" 'not in the exports'
  check fail padded-uuid         "sedi 's/^var.concept.ciel.169214.uuid=.*/var.concept.ciel.169214.uuid=169214AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/' $VARS" 'not in the exports'
  check fail wrong-concept       "sedi 's/^var.concept.ciel.299.uuid=.*/var.concept.ciel.299.uuid=306AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/' $VARS" 'is CIEL 306'
  check fail not-a-test          "sedi 's/^var.concept.ciel.299.uuid=.*/var.concept.ciel.299.uuid=703AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/' $VARS" 'is not orderable'
  check fail panel-of-nothing    "sedi 's/^var.concept.ciel.299.uuid=.*/var.concept.ciel.299.uuid=166374AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/' $VARS" 'has no members'
  check fail local-test-answer   "sedi '/cancer-screening-pap-smear.uuid},,/s/var.concept.ciel.145808.uuid/var.concept.lab.test-catalogue.missing/' $SCREEN" 'is in no export'
  check fail not-in-viewer       "sedi '/infection-serology/s/;\${var.concept.ciel.299.uuid}//' $CSV" 'in no results group'
fi

echo "lab-catalogue: $passed passed, $failed failed"
[[ $failed -eq 0 ]]
