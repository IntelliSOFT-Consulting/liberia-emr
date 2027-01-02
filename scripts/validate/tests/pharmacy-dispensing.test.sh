#!/usr/bin/env bash
# Tests for scripts/validate/pharmacy-dispensing.sh (LE-31).
#
#   scripts/validate/tests/pharmacy-dispensing.test.sh [--ocl <dir of OCL export zips>]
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

PHARMACY=content-packages/content-liberia-pharmacy/configuration
COMMON=content-packages/content-common/configuration
CONF=$PHARMACY/frontend_configuration/config-pharmacy.json
VARS=$PHARMACY/variables.properties
DRUGS=$PHARMACY/backend_configuration/drugs/drugs-pharmacy.csv
UNITS=$COMMON/backend_configuration/globalproperties/drugorder-properties-common.xml
FREQ=$COMMON/backend_configuration/orderfrequencies/orderfrequencies.csv

sedi() { local file="${!#}"; sed -i.bak "$@" && rm -f "$file.bak"; }

check() {  # check <pass|fail> <name> <edit> <expected message>
  local want="$1" name="$2" edit="$3" message="${4:-}" got=pass out
  rm -rf "$work/repo"
  for p in common liberia-national liberia-mch liberia-lab liberia-pharmacy; do
    mkdir -p "$work/repo/content-packages/content-$p"
    cp -R "$ROOT/content-packages/content-$p/configuration" "$work/repo/content-packages/content-$p/"
  done
  rm -f "$work/repo/$COMMON"/backend_configuration/ocl/*.zip
  (cd "$work/repo" && eval "$edit")
  out="$("$ROOT/scripts/validate/pharmacy-dispensing.sh" --root "$work/repo" ${OCL:+--ocl "$OCL"} 2>&1)" || got=fail
  if [[ "$got" == "$want" && "$out" == *"$message"* ]]; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1)); echo "FAILED: $name (wanted $want, got $got)"; echo "$out"
  fi
}

check pass unchanged ':' ' 0 with an equivalent product, 47 without an ingredient'
check pass equivalent-product "sed -n '/Acetaminophen 500mg tablet/s/500mg/500 mg/gp' $DRUGS >> $DRUGS" ' 2 with an equivalent product'
# A demo build has only the MOH export in content-common.
[[ -n "$OCL" ]] || check pass demo-build "mkdir -p $COMMON/backend_configuration/ocl && python3 -c \"import zipfile; zipfile.ZipFile('$COMMON/backend_configuration/ocl/lib-mch-ciel-1.0.13.zip', 'w').writestr('export.json', '{}')\"" 'were NOT checked'
check fail modify-prescription  "sedi 's/\"allowModifyingPrescription\": false/\"allowModifyingPrescription\": true/' $CONF" "needs the MOH's decision"
check fail no-quantity-limit    "sedi 's/\"restrictTotalQuantityDispensed\": true/\"restrictTotalQuantityDispensed\": false/' $CONF" 'more than was prescribed'
check fail part-dispense-ends   "sedi 's/\"completeOrderWithThisDispense\": false/\"completeOrderWithThisDispense\": true/' $CONF" 'ends the prescription by default'
check fail undeclared-list      "sedi '/^var.concept.ciel.167862.uuid=/d' $VARS" 'not declared'
check fail drug-without-concept "sedi 's/\${var.concept.ciel.70116.uuid}//' $DRUGS" 'is not a ${var.*} reference'
GROUPS_XML=$PHARMACY/backend_configuration/globalproperties/gp-allergy-check.xml
check fail undeclared-ingredient "sedi 's/,\${var.concept.ciel.73667.uuid}/,\${var.concept.ciel.nobody.uuid}/' $DRUGS" 'Ingredient 2'
check fail group-not-json        "sedi 's/\]$/],,/' $GROUPS_XML" 'not JSON'
check fail group-of-no-drug      "sedi 's/var.concept.ciel.77413.uuid/var.concept.ciel.71617.uuid/' $GROUPS_XML" 'is an ingredient of no drug'
if [[ -n "$OCL" ]]; then
  check fail padded-uuid        "sedi 's/^var.concept.ciel.167859.uuid=.*/var.concept.ciel.167859.uuid=167859AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/' $VARS" 'not an active concept'
  check fail no-out-of-stock    "sedi 's/^var.concept.ciel.168099.uuid=.*/var.concept.ciel.168099.uuid=2de6e1be-f2dd-4ba0-9516-8a611aa2af9b/' $VARS" 'no answer for out of stock'
  check fail units-not-a-set    "sedi 's/dosing-units/unknown/' $UNITS" 'has no loaded members'
  check fail unknown-frequency  "sedi 's/CIEL:162249/CIEL:1513/' $FREQ" 'class Frequency'
fi

echo "pharmacy-dispensing: $passed passed, $failed failed"
[[ $failed -eq 0 ]]
