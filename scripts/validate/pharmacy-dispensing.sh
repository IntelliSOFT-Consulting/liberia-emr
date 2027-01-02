#!/usr/bin/env bash
# Checks what prescribing and dispensing need in order to work (LE-31).
#
#   scripts/validate/pharmacy-dispensing.sh [--root <dir>] [--ocl <dir of OCL export zips>]
#
# Always: the dispensing options in config-pharmacy.json work together, its answer lists are
# declared, and every drug names a declared concept.
#
# With the OCL exports: the pause, close and substitution lists have answers, "Medications
# unavailable" is one of them, fhir2 can store each dispense status, the unit and route sets have
# members, every order frequency has a concept of class Frequency, and every drug concept exists.
# Without --ocl it uses content-common's ocl/*.zip if the *-common.zip exports were fetched, and says
# so when it cannot check, as on a demo build.
# Drug concepts that only the MOH collection (lib-*.zip, needs a token) supplies are counted, and
# are a failure only when that export is there.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OCL=""
while [[ $# -gt 0 ]]; do
  case "$1" in
    --root) ROOT="$2"; shift 2 ;;
    --ocl)  OCL="$2";  shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

python3 - "$ROOT" "$OCL" <<'PY'
import csv, glob, json, os, re, sys, zipfile

root, ocl = sys.argv[1], sys.argv[2]
pkgs = os.path.join(root, "content-packages")
common = os.path.join(pkgs, "content-common/configuration")
pharmacy = os.path.join(pkgs, "content-liberia-pharmacy/configuration")
APP = "@openmrs/esm-dispensing-app"
OUT_OF_STOCK = "1754"                              # Medications unavailable
STATUSES = ("completed", "on-hold", "declined")    # what the app sends for dispense, pause, close

problems = []

variables = {}
LAYERS = ("content-common", "content-liberia-national", "content-liberia-mch", "content-liberia-lab",
          "content-liberia-pharmacy")
for layer in LAYERS:
    with open(os.path.join(pkgs, layer, "configuration/variables.properties"), encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, _, v = line.partition("=")
                variables[k.strip()] = v.strip()

def resolve(where, text):
    """The UUID behind a ${var.*} reference, or None after recording the problem."""
    m = re.fullmatch(r"\$\{(var\.[^}]+)\}", (text or "").strip())
    if not m:
        problems.append(f"{where}: {text!r} is not a ${{var.*}} reference")
    elif m.group(1) not in variables:
        problems.append(f"{where}: {m.group(1)} is not declared by pharmacy or an earlier layer")
    else:
        return variables[m.group(1)]

def rows(path):
    with open(path, encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))

# --- config-pharmacy.json ---
with open(os.path.join(pharmacy, "frontend_configuration/config-pharmacy.json"), encoding="utf-8") as f:
    app = json.load(f)[APP]
modify = app["dispenseBehavior"]["allowModifyingPrescription"]
count = app["dispenseBehavior"]["restrictTotalQuantityDispensed"]
if modify:
    problems.append("config: allowModifyingPrescription is true, so anyone who dispenses can change product, dose,"
                    " route and frequency. That needs the MOH's decision (docs/metadata-specs/pharmacy.md)")
if not count:
    problems.append("config: restrictTotalQuantityDispensed is false, so more than was prescribed can be dispensed")
if app.get("completeOrderWithThisDispense"):
    problems.append("config: completeOrderWithThisDispense is on, so a part dispense ends the prescription by default")
value_sets = {name: resolve(f"config: {name}", app["valueSets"][name]["uuid"])
              for name in ("reasonForPause", "reasonForClose", "substitutionReason", "substitutionType")}

# --- drugs ---
drugs = rows(os.path.join(pharmacy, "backend_configuration/drugs/drugs-pharmacy.csv"))
INGREDIENTS = [c for c in drugs[0] if c.startswith("Ingredient ")]
refs = []       # (drug name, column, concept uuid)
for d in drugs:
    for column in ("Concept Drug", "Concept Dosage Form", *INGREDIENTS):
        if column == "Concept Drug" or d[column]:
            uuid = resolve(f"drug {d['Name']!r}, {column}", d[column])
            if uuid:
                refs.append((d["Name"], column, uuid))
# The allergy check compares by ingredient, and by the groups of this setting (LE-721, docs/metadata-specs/allergies.md).
known = {uuid for _, column, uuid in refs if column in INGREDIENTS}
if not known:
    problems.append("drugs: no ingredients, so no medicine can be compared with an allergy")
with open(os.path.join(pharmacy, "backend_configuration/globalproperties/gp-allergy-check.xml"), encoding="utf-8") as f:
    setting = re.search(r"<property>liberiaemr.allergyCheck.groups</property>\s*<value>(.*?)</value>", f.read(), re.S)
try:
    groups = json.loads(setting.group(1)) if setting else {}
except ValueError as e:
    groups = {}
    problems.append(f"allergy groups: not JSON ({e})")
if not groups:
    problems.append("allergy groups: none, so no medicine is compared by group")
for group, listed in groups.items():
    uuid = resolve("allergy groups", group)
    if uuid:
        refs.append((f"allergy group {group}", "group", uuid))
    for one in listed:
        uuid = resolve(f"allergy group {group}", one)
        if uuid and uuid not in known:
            problems.append(f"allergy group {group}: {one} is an ingredient of no drug")
without = sum(1 for d in drugs if not any(d[c] for c in INGREDIENTS))
bare = sum(1 for d in drugs if not d["Strength"] or not d["Concept Dosage Form"])
# Products that the interim substitution rule could exchange. It is not built while there are none
# (docs/metadata-specs/pharmacy.md).
products = [(d["Concept Drug"], "".join(d["Strength"].lower().split()), d["Concept Dosage Form"])
            for d in drugs if d["Strength"] and d["Concept Dosage Form"] and not d["Void/Retire"]]
same = sum(1 for p in products if products.count(p) > 1)

# --- the exports ---
zips = sorted(glob.glob(os.path.join(ocl or os.path.join(common, "backend_configuration/ocl"), "*.zip")))
if ocl and not zips:
    sys.exit(f"FAIL: no OCL exports in {ocl}")
# A demo build keeps the shared exports in content-demo and leaves only the MOH one here. That is not
# enough to check against; the production builds in the same pipeline do check.
if not ocl and not any(z.endswith("-common.zip") for z in zips):
    zips = []
# Demo-only dictionaries, which a production build does not load.
zips = [z for z in zips if not any(d in os.path.basename(z)
                                   for d in ("DemoQueueConcepts", "DemoPrograms", "GenericDemoForm"))]
if zips:
    by_uuid, by_id, members, status_codes, snomed = {}, {}, {}, set(), set()
    for z in zips:
        with zipfile.ZipFile(z) as f:
            export = json.loads(f.read("export.json"))
        for c in export.get("concepts") or []:
            by_uuid[c["external_id"]] = by_id[str(c["id"])] = c
        for m in export.get("mappings") or []:
            if m.get("retired"):
                continue
            source = m.get("to_source_name") or ""
            if m["map_type"] == "CONCEPT-SET":
                members.setdefault(str(m["from_concept_code"]), set()).add(str(m["to_concept_code"]))
            elif m["map_type"] == "SAME-AS" and source == "HL7-MedicationDispenseStatus":
                status_codes.add(m["to_concept_code"])
            elif m["map_type"] == "SAME-AS" and source.startswith("SNOMED"):
                snomed.add(str(m["from_concept_code"]))

    def loaded_members(where, uuid):
        c = by_uuid.get(uuid)
        if not c or c.get("retired"):
            problems.append(f"{where}: {uuid} is not an active concept in the exports")
            return set()
        found = {k for k in members.get(str(c["id"]), ()) if k in by_id}
        if not found:
            problems.append(f"{where}: CIEL {c['id']} has no loaded members")
        return found

    for name, uuid in value_sets.items():
        if uuid:
            found = loaded_members(f"config: {name}", uuid)
            if name.startswith("reasonFor") and found and OUT_OF_STOCK not in found:
                problems.append(f"config: {name} has no answer for out of stock (CIEL {OUT_OF_STOCK})")

    for status in STATUSES:
        if status not in status_codes:
            problems.append(f"no loaded concept is mapped to the dispense status {status!r}, so fhir2 cannot save it")

    with open(os.path.join(common, "backend_configuration/globalproperties/drugorder-properties-common.xml"), encoding="utf-8") as f:
        properties = dict(re.findall(r"<property>(.*?)</property>\s*<value>(.*?)</value>", f.read()))
    for name in ("order.drugDosingUnitsConceptUuid", "order.drugRoutesConceptUuid",
                 "order.drugDispensingUnitsConceptUuid", "order.durationUnitsConceptUuid"):
        uuid = resolve(name, properties.get(name))
        found = loaded_members(name, uuid) if uuid else set()
        # Core rejects a duration whose unit has no SNOMED CT code.
        if name.startswith("order.duration") and found - snomed:
            problems.append(f"{name}: CIEL {sorted(found - snomed)} have no SNOMED CT mapping")

    for r in rows(os.path.join(common, "backend_configuration/orderfrequencies/orderfrequencies.csv")):
        cid = r["Concept frequency"].removeprefix("CIEL:")
        if cid not in by_id or by_id[cid]["concept_class"] != "Frequency":
            problems.append(f"order frequency CIEL {cid}: no loaded concept of class Frequency")

    local = set()
    for layer in LAYERS:
        for path in glob.glob(os.path.join(pkgs, layer, "configuration/backend_configuration/concepts/*.csv")):
            for r in rows(path):
                uuid = (r.get("Uuid") or "").strip()
                m = re.fullmatch(r"\$\{(var\.[^}]+)\}", uuid)
                local.add(variables.get(m.group(1)) if m else uuid)
    missing = [r for r in refs if r[2] not in by_uuid and r[2] not in local]
    if missing:
        names = {r[0] for r in missing}
        if any(os.path.basename(z).startswith("lib-") for z in zips):
            problems += [f"drug {n!r}: {column} {uuid} is in no export and no concepts/ file" for n, column, uuid in missing]
        else:
            print(f"NOTE: {len(names)} drugs need concepts that only the MOH collection (lib-*.zip) can supply.")
            print("      It was not found, so they were NOT checked. A drug without its medicine concept does not load.")
else:
    print("NOTE: no OCL exports found, so answer lists, dispense statuses, units, frequencies and drug")
    print("      concepts were NOT checked. Pass --ocl <dir>.")

for p in problems:
    print(f"  {p}", file=sys.stderr)
if problems:
    sys.exit("FAIL: pharmacy dispensing")
print(f"OK: pharmacy dispensing, {len(drugs)} drugs ({bare} without a strength or dosage form,"
      f" {same} with an equivalent product, {without} without an ingredient), "
      + (f"checked against {len(zips)} OCL exports" if zips else "references only"))
PY
