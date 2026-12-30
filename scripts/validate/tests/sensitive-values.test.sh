#!/usr/bin/env bash
# Tests for scripts/validate/sensitive-values.sh.
#
#   scripts/validate/tests/sensitive-values.test.sh
#
# Each case makes one change in a copy of the real files. A mistake must fail and be named.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"
GP=configuration/backend_configuration/globalproperties
NATIONAL=content-packages/content-liberia-national/$GP/gp-sensitive-values.xml
SITE=content-packages/content-site-careysburg/$GP/gp-facility-careysburg.xml
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
passed=0 failed=0

(cd "$ROOT" && tar cf - --exclude=target --exclude='*.zip' --exclude=content-demo content-packages/*/configuration) \
  | { mkdir "$work/clean"; tar xf - -C "$work/clean"; }

check() { # name, expected text ("" = must pass), file, sed expression
  local copy="$work/case" out status=0
  rm -rf "$copy"; cp -r "$work/clean" "$copy"
  if [[ -n "${3:-}" ]]; then
    sed -i -E "$4" "$copy/$3"
    ! cmp -s "$copy/$3" "$work/clean/$3" || { echo "FAIL $1: the change was not made"; failed=$((failed + 1)); return; }
  fi
  out="$(SENSITIVE_VALUES_ROOT="$copy" "$HERE/../sensitive-values.sh" 2>&1)" || status=$?
  if { [[ -z "$2" && $status == 0 ]]; } || { [[ -n "$2" && $status != 0 && "$out" == *"$2"* ]]; }; then
    echo "ok   $1"; passed=$((passed + 1))
  else
    echo "FAIL $1 (exit $status)"; printf '%s\n' "$out"; failed=$((failed + 1))
  fi
}
site() { # property, value
  echo "s#</globalProperties>#<globalProperty><property>liberiaemr.sensitiveValues.$1</property><value>$2</value></globalProperty></globalProperties>#"
}

check "the real files pass" ""
check "a site may switch it on" "" "$SITE" "$(site enabled.site true)"
check "a site may add rules" "" "$SITE" "$(site rules.careysburg '{"questions":["${var.concept.hiv.who-stage.uuid}"]}')"
check "a site may not set the administrator's switch" "not liberiaemr.sensitiveValues.enabled" "$SITE" "$(site enabled true)"
check "a site may not set the national rules" "not liberiaemr.sensitiveValues.rules.national" "$SITE" "$(site rules.national '{}')"
check "a switch that is not true or false" "not true or false" "$SITE" "$(site enabled.site yes)"
check "the national switch is on" "must be off" "$NATIONAL" 's#<value>false</value>#<value>true</value>#'
check "a raw UUID" "is not a \${var.*} variable" "$NATIONAL" 's/\$\{var\.concept\.hiv\.test-result\.uuid\}/50e845c3-7824-43ee-9d6e-181dda663dac/'
check "an unknown variable" "is not declared for this layer" "$NATIONAL" 's/hiv\.test-result\.uuid/hiv.test-reslt.uuid/'
check "a variable of another kind" "is in questions" "$NATIONAL" 's/"questions":\[/&"${var.form.hiv-testing.uuid}",/'
check "a misspelt list" "is not a list the module knows" "$NATIONAL" 's/"questions"/"question"/'
check "broken JSON" "is not a JSON object" "$NATIONAL" 's/<value>\{"comment"/<value>{{"comment"/'
check "a role holds the privilege" "no role holds" content-packages/content-common/configuration/backend_configuration/roles/roles-common.csv \
  '$s/$/;View Sensitive Values/'

echo "$passed passed, $failed failed"
[[ $failed == 0 ]]
