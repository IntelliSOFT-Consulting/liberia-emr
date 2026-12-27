#!/usr/bin/env bash
# Tests for scripts/validate/billing-content.sh (LE-34).
#
#   scripts/validate/tests/billing-content.test.sh
#
# Each case changes a copy of the content and says whether the check should pass.
# The prices below are test values, not fees.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
passed=0; failed=0

NAT=content-packages/content-liberia-national/configuration
SITE=content-packages/content-site-barnersville/configuration
SERVICES=$NAT/backend_configuration/billableservices/billableservices-national.csv
PRICES=$NAT/backend_configuration/cashieritemprices/cashieritemprices-national.csv
MODES=$NAT/backend_configuration/paymentmodes/paymentmodes-national.csv
POINTS=$SITE/backend_configuration/cashpoints/cashpoints-barnersville.csv
TEMPLATES=docs/metadata-specs/templates/fee-schedule

sedi() { local file="${!#}"; sed -i.bak "$@" && rm -f "$file.bak"; }

# A facility fee schedule made from the templates: one laboratory test and its price.
fee_schedule() {
  local dir=$SITE/backend_configuration
  mkdir -p $dir/billableservices $dir/cashieritemprices
  printf 'var.billableservice.test.uuid=11111111-1111-4111-8111-111111111111\nvar.cashieritemprice.test.uuid=22222222-2222-4222-8222-222222222222\n' >> $SITE/variables.properties
  cp $TEMPLATES/billableservices-SITE.csv $dir/billableservices/billableservices-barnersville.csv
  cp $TEMPLATES/cashieritemprices-SITE.csv $dir/cashieritemprices/cashieritemprices-barnersville.csv
  echo '${var.billableservice.test.uuid},,Test,T,${var.concept.ciel.1643.uuid},${var.concept.national.registration-services.uuid},Enabled' >> $dir/billableservices/billableservices-barnersville.csv
  echo "\${var.cashieritemprice.test.uuid},,Test,$1,\${var.paymentmode.cash.uuid},\${var.billableservice.test.uuid}" >> $dir/cashieritemprices/cashieritemprices-barnersville.csv
}

check() {  # check <pass|fail> <name> <edit> [expected message]
  local want="$1" name="$2" edit="$3" message="${4:-}" got=pass out
  rm -rf "$work/repo"; mkdir -p "$work/repo/docs/metadata-specs"
  (cd "$ROOT" && find content-packages -name target -prune -o -type f \
      \( -name variables.properties -o -name 'config-*.json' -o -path '*/globalproperties/*' \
         -o -path '*/paymentmodes/*' -o -path '*/cashpoints/*' -o -path '*/billableservices/*' \
         -o -path '*/cashieritemprices/*' -o -path '*/locations/*' \) -print0 \
    | tar --null -T - -cf -) | tar -xf - -C "$work/repo"
  cp -R "$ROOT/docs/metadata-specs/templates" "$work/repo/docs/metadata-specs/"
  (cd "$work/repo" && eval "$edit")
  out="$("$ROOT/scripts/validate/billing-content.sh" --root "$work/repo" 2>&1)" || got=fail
  if [[ "$got" == "$want" && "$out" == *"$message"* ]]; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1)); echo "FAILED: $name (wanted $want, got $got)"; echo "$out"
  fi
}

check pass unchanged ':'
check pass no-fee-schedule       "rm $SERVICES $PRICES"
check pass facility-fee-schedule 'fee_schedule 1.50'
check fail price-is-zero         'fee_schedule 0' 'must be a number above 0'
check fail price-is-blank        'fee_schedule ""' "'price' is empty"
check fail price-with-currency   'fee_schedule "LRD 1"' 'must be a number above 0'
check fail service-without-price "rm $PRICES" 'enabled without a price'
check fail price-without-service "rm $SERVICES" 'billable service is not loaded'
check fail stock-item-price      "sedi -e '1s/Billable Service/Stock Item/' $PRICES" 'made in the application'
check fail service-type-by-name  "sedi 's/\${var.concept.national.registration-services.uuid}/Registration Services/' $SERVICES" 'not a name'
check fail unread-column         "sedi '1s/Price/Amount/' $PRICES" 'does not read the column'
check fail undeclared-variable   "sedi '/^var.paymentmode.cash.uuid=/d' $NAT/variables.properties" 'do not declare'
check fail no-mobile-money       "sedi '/Mobile Money/d' $MODES" "named 'Mobile Money'"
check fail site-no-cash-point    "rm $POINTS" 'has 0 cash points'
check fail cash-point-elsewhere  "sedi 's/,Barnersville OPD\$/,Careysburg OPD/' $POINTS" 'is not a location of'
check fail cash-point-not-in-app "sedi 's/var.billing.cashPoint.barnersville.uuid/var.location.opd.uuid/' $SITE/frontend_configuration/config-site.json" 'does not name'
check fail one-cashier-for-all   "sedi 's/\"cashPoint\":/\"cashier\": \"x\", \"cashPoint\":/' $SITE/frontend_configuration/config-site.json" 'postBilledItems.cashier'
check fail currencies-differ     "sedi 's/\"defaultCurrency\": \"LRD\"/\"defaultCurrency\": \"USD\"/' $NAT/frontend_configuration/config-national.json" 'the receipt'
check fail amount-in-template    "echo 'x,,x,1,x,x' >> $TEMPLATES/cashieritemprices-SITE.csv" 'header row alone'

echo "billing-content: $passed passed, $failed failed"
[[ $failed -eq 0 ]]
