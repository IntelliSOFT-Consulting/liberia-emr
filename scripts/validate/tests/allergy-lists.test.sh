#!/usr/bin/env bash
# Tests for scripts/validate/allergy-lists.sh (LE-697).
#
#   scripts/validate/tests/allergy-lists.test.sh [--ocl <dir of OCL export zips>]
#
# Each case breaks a copy of the content one way and expects the check to fail. The exports here are
# made for the test. With --ocl the unchanged content is also checked against the real ones.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
OCL=""
[[ "${1:-}" == "--ocl" ]] && OCL="$2"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
passed=0; failed=0

NAT=content-packages/content-liberia-national/configuration
CONF=$NAT/frontend_configuration/config-national.json
VARS=$NAT/variables.properties
LIFT=scripts/build/lift-common-content.sh

sedi() { local file="${!#}"; sed -i.bak "$@" && rm -f "$file.bak"; }

# An export with the four sets, one member and "Other" in each, and the severities. $1 edits it (Python).
export_with() {
  mkdir -p exports
  python3 - "$1" <<'PY'
import json, sys, zipfile
pad = lambda i: str(i) + "A" * (36 - len(str(i)))
sets = {162552: 162297, 162553: 162172, 162554: 162538, 162555: 512}
concepts = [{"id": str(i), "external_id": pad(i), "retired": False}
            for i in [*sets, *sets.values(), 5622, 1498, 1499, 1500]]
mappings = [{"map_type": "CONCEPT-SET", "from_concept_code": str(s), "to_concept_code": str(m), "retired": False}
            for s, member in sets.items() for m in (member, 5622)]
exec(sys.argv[1])
with zipfile.ZipFile("exports/test.zip", "w") as z:
    z.writestr("export.json", json.dumps({"concepts": concepts, "mappings": mappings}))
PY
}

check() {  # check <pass|fail> <name> <edit> [expected message] [exports]
  local got=pass out
  rm -rf "$work/repo"; mkdir -p "$work/repo/scripts/build"
  (cd "$ROOT" && find content-packages -name target -prune -o -type f \
      \( -name variables.properties -o -name config-national.json -o -path '*/concepts/*.csv' \) -print0 \
    | tar --null -T - -cf -) | tar -xf - -C "$work/repo"
  cp "$ROOT/$LIFT" "$work/repo/scripts/build/"
  (cd "$work/repo" && eval "$3")
  local from="${5:-}"
  [[ -n "$from" || ! -d "$work/repo/exports" ]] || from="$work/repo/exports"
  out="$("$ROOT/scripts/validate/allergy-lists.sh" --root "$work/repo" ${from:+--ocl "$from"} 2>&1)" || got=fail
  if [[ "$got" == "$1" && "$out" == *"${4:-}"* ]]; then
    passed=$((passed + 1))
  else
    failed=$((failed + 1)); echo "FAILED: $2 (wanted $1, got $got)"; echo "$out"
  fi
}

check pass unchanged ':' 'NOT checked'
check fail no-list-in-config   "sedi '/\"foodAllergenUuid\"/d' $CONF" 'foodAllergenUuid must name'
check fail undeclared-variable "sedi '/^var.concept.ciel.162555.uuid=/d' $VARS" 'allergyReactionUuid must name'
check fail export-left-out     "sedi 's/\"DemoPrograms\"/\"AllergySet\"/' $LIFT" 'leaves out CIELAllergySet'
check fail made-twice          "printf 'Uuid,Void/Retire\n\${var.concept.ciel.162552.uuid},\n' > $NAT/backend_configuration/concepts/x.csv" 'makes the drugAllergenUuid set'
check pass with-exports        "export_with ''" 'checked against 1 OCL exports'
check fail set-missing         "export_with 'concepts = [c for c in concepts if c[\"id\"] != \"162552\"]'" 'drugAllergenUuid: 162552'
check fail set-retired         "export_with 'concepts[1][\"retired\"] = True'" 'foodAllergenUuid: 162553'
check fail set-empty           "export_with 'mappings = [m for m in mappings if m[\"to_concept_code\"] != \"162538\"]'" 'the list is empty'
check fail member-missing      "export_with 'concepts = [c for c in concepts if c[\"id\"] != \"512\"]'" 'member CIEL 512'
check fail no-other-reaction   "export_with 'mappings.pop()'" 'does not offer Other'
check fail severity-missing    "export_with 'concepts.pop()'" 'severeReactionUuid: 1500'
[[ -z "$OCL" ]] || check pass real-exports ':' 'checked against' "$OCL"

echo "allergy-lists: $passed passed, $failed failed"
[[ $failed -eq 0 ]]
