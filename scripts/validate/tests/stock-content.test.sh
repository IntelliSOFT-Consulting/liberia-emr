#!/usr/bin/env bash
# Tests for scripts/validate/stock-content.sh (LE-33).
#
#   scripts/validate/tests/stock-content.test.sh
#
# Each case changes a copy of the content and says whether the check should pass.
# The IDs and numbers below are test values, not stock.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
CHECK="$ROOT/scripts/validate/stock-content.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
passed=0; failed=0

NAT=content-packages/content-liberia-national/configuration
JOBS=$NAT/backend_configuration/liquibase/stock-management.xml
MENU=$NAT/frontend_configuration/config-national.json
GP=content-packages/content-liberia-pharmacy/configuration/backend_configuration/globalproperties/gp-stock-management.xml
SITE=content-packages/content-site-barnersville/configuration/backend_configuration/locations/locations-barnersville.csv
ROLES=content-packages/content-common/configuration/backend_configuration/roles/roles_stockmanagement-common.csv
TEMPLATE=docs/metadata-specs/templates/stock/stock-items-SITE.csv

sedi() { local file="${!#}"; sed -i.bak "$@" && rm -f "$file.bak"; }

result() {  # result <want> <got> <name> <expected message> <output>
  if [[ "$1" == "$2" && "$5" == *"$4"* ]]; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1)); echo "FAILED: $3 (wanted $1, got $2)"; echo "$5"
  fi
}

check() {  # check <pass|fail> <name> <edit> [expected message]
  local got=pass out
  rm -rf "$work/repo"; mkdir -p "$work/repo/docs/metadata-specs"
  (cd "$ROOT" && find content-packages -name target -prune -o -type f \
      \( -name variables.properties -o -name 'config-*.json' -o -path '*/globalproperties/*' \
         -o -path '*/liquibase/*' -o -path '*/roles/*' -o -path '*/locations/*' \) -print0 \
    | tar --null -T - -cf -) | tar -xf - -C "$work/repo"
  cp -R "$ROOT/docs/metadata-specs/templates" "$work/repo/docs/metadata-specs/"
  (cd "$work/repo" && eval "$3")
  out="$("$CHECK" --root "$work/repo" 2>&1)" || got=fail
  result "$1" "$got" "$2" "${4:-}" "$out"
}

items() {  # items <pass|fail> <name> <row> [expected message] [option]
  local got=pass out
  { cat "$ROOT/$TEMPLATE"; [[ -z "$3" ]] || printf '%b\n' "$3"; } > "$work/items.csv"
  out="$("$CHECK" --items "$work/items.csv" ${5:+"$5"} 2>&1)" || got=fail
  result "$1" "$got" "$2" "${4:-}" "$out"
}

check pass unchanged ':'
check fail no-store            "sedi 's/Tag|Main Store/Tag|County/' $SITE" 'has 0 locations tagged Main Store'
check fail two-stores          "sedi '/location.ward/s/TRUE,,,,TRUE,TRUE,,,/TRUE,,,,TRUE,TRUE,,,TRUE/' $SITE" 'has 2 locations tagged Main Store'
check pass separate-store      "sedi '/location.pharmacy/s/TRUE,TRUE,TRUE,TRUE/TRUE,TRUE,,TRUE/' $SITE; echo 'x,,Test Store,,,,,,,,,,,TRUE,,,,,,,' >> $SITE"
check fail pharmacy-no-stock   "sedi 's/Tag|Main Pharmacy/Tag|County/' $SITE; sedi '/location.pharmacy/s/TRUE,TRUE,TRUE,TRUE/TRUE,TRUE,,TRUE/' $SITE; echo 'x,,Test Store,,,,,,,,,,,TRUE,,,,,,,' >> $SITE" 'cannot hold stock'
check fail mail-host-left-out  "rm $GP" 'mail.smtp_host must be set, and empty'
check fail mail-host-set       "sedi 's#<value></value>#<value>mail.example.org</value>#' $GP" 'mail.smtp_host must be set, and empty'
check fail jobs-not-included   "sedi '/stock-management.xml/d' $NAT/backend_configuration/liquibase/liquibase.xml" 'does not include'
check fail jobs-not-started    "sedi '/start_on_startup/d' $JOBS" 'StockBatchExpiryJob is not started'
check fail one-job-not-started "sedi 's/StockRuleEvaluationJob/Other/' $JOBS" 'StockRuleEvaluationJob is not started'
check fail role-renamed        "sedi 's/,Inventory Clerk,/,Store Clerk,/' $ROLES" "'Inventory Clerk' must exist"
check fail not-in-menu         "sedi '/\"add\": \\[\"stock-management/d' $MENU" 'not in the app menu'
check fail menu-for-everyone   "sedi 's/App: stockmanagement.dashboard/Get Locations/' $MENU" 'shown only for'
check fail item-in-template    "echo '1,,yes,,,1,1,1,,,,,,,' >> $TEMPLATE" 'header row alone'

items pass drug                '1,,yes,,,2,3,10,,,,,,,'
items pass non-drug            ',5,no,,,2,3,1,,,,,,,'
items pass reorder-level       '1,,yes,30,4,2,3,10,,,,20,3,,'
items fail no-items            '' 'no items'
items fail no-id               ',,yes,,,2,3,10,,,,,,,' 'needs a Drug ID or a Concept Id'
items fail both-ids            '1,5,yes,,,2,3,10,,,,,,,' 'and not both'
items fail name-not-id         'Amoxicillin,,yes,,,2,3,10,,,,,,,' 'whole number above 0'
items fail same-item-twice     '1,,yes,,,2,3,10,,,,,,,\n1,,yes,,,2,3,20,,,,,,,' 'same item as row 2'
items fail expires-blank       '1,,,,,2,3,10,,,,,,,' 'Expires must be'
items fail pack-size-zero      '1,,yes,,,2,3,0,,,,,,,' 'above 0'
items fail unit-missing        '1,,yes,,,,3,10,,,,,,,' 'Dispensing Unit is empty'
items fail level-without-unit  '1,,yes,,,2,3,10,,,,20,,,' 'go together'
items fail short-row           '1,,yes,,,2,3,10' 'has 8 cells'
items fail price               '1,,yes,,,2,3,10,,,,,,5,3' 'has a purchase price'
items pass approved-price      '1,,yes,,,2,3,10,,,,,,5,3' '' --prices-approved

echo "stock-content: $passed passed, $failed failed"
[[ $failed -eq 0 ]]
