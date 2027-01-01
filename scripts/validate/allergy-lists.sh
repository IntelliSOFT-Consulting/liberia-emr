#!/usr/bin/env bash
# Checks that the chart's allergy form has its lists (LE-697).
#
#   scripts/validate/allergy-lists.sh [--root <dir>] [--ocl <dir of OCL export zips>]
#
# The form lists the members of four CIEL sets: medicines, foods, other allergens and reactions. An
# absent set is no error anywhere. The form then opens with that list empty.
#
# Always: config-national.json names the eight concepts the form needs, no content CSV makes one of
# them a second time, and lift-common-content.sh does not leave out the export that brings them.
# With the OCL exports: each set is there and has members, its members are there, the reactions offer
# "Other", and the three severities and "Other" exist. Without --ocl it uses the *-common.zip exports
# of content-common, or those of content-demo on a demo build, and says so when there are none.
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
APP = "@openmrs/esm-patient-allergies-app"
EXPORT = "CIELAllergySet"
SETS = ("drugAllergenUuid", "foodAllergenUuid", "environmentalAllergenUuid", "allergyReactionUuid")
SINGLE = ("mildReactionUuid", "moderateReactionUuid", "severeReactionUuid", "otherConceptUuid")
problems = []

def variables(*packages):
    found = {}
    for package in packages:
        with open(os.path.join(pkgs, package, "configuration/variables.properties"), encoding="utf-8") as f:
            for line in f:
                k, sep, v = line.strip().partition("=")
                if sep and not k.startswith("#"):
                    found[k.strip()] = v.strip()
    return found

# --- the configuration ---
national = os.path.join(pkgs, "content-liberia-national/configuration/frontend_configuration/config-national.json")
with open(national, encoding="utf-8") as f:
    concepts = json.load(f).get(APP, {}).get("concepts", {})
declared = variables("content-common", "content-liberia-national")
wanted = {}
for name in SETS + SINGLE:
    m = re.fullmatch(r"\$\{(var\.[^}]+)\}", concepts.get(name, ""))
    if m and m.group(1) in declared:
        wanted[name] = declared[m.group(1)]
    else:
        problems.append(f"config: {name} must name a declared variable, not {concepts.get(name)!r}")

# --- loaded once: the exports bring these concepts, so no CSV may make them again ---
for path in sorted(glob.glob(os.path.join(pkgs, "*/configuration/backend_configuration/concepts/*.csv"))):
    package = os.path.relpath(path, pkgs).split(os.sep)[0]
    known = {**declared, **variables(package)}
    with open(path, encoding="utf-8-sig", newline="") as f:
        for row in csv.DictReader(f):
            uuid = (row.get("Uuid") or "").strip()
            m = re.fullmatch(r"\$\{(var\.[^}]+)\}", uuid)
            uuid = known.get(m.group(1)) if m else uuid
            for name in SETS:
                if uuid and uuid == wanted.get(name):
                    problems.append(f"{package}/{os.path.basename(path)}: makes the {name} set, which {EXPORT} brings")

with open(os.path.join(root, "scripts/build/lift-common-content.sh"), encoding="utf-8") as f:
    left_out = re.search(r"DEMO_ONLY_PATTERNS=\((.*?)\)", f.read(), re.S)
if not left_out:
    problems.append("lift-common-content.sh: DEMO_ONLY_PATTERNS was not found")
elif any(p in f"openmrs_{EXPORT}_" for p in re.findall(r'"([^"]+)"', left_out.group(1))):
    problems.append(f"lift-common-content.sh leaves out {EXPORT}, which brings the allergy lists")

# --- the exports ---
def exports(package):
    return sorted(glob.glob(os.path.join(pkgs, package, "configuration/backend_configuration/ocl/*.zip")))

if ocl:
    zips = sorted(glob.glob(os.path.join(ocl, "*.zip")))
    if not zips:
        sys.exit(f"FAIL: no OCL exports in {ocl}")
else:
    zips = exports("content-common")
    # A demo build keeps the shared exports in content-demo and leaves only the MOH one here.
    if not any(z.endswith("-common.zip") for z in zips):
        zips = zips + exports("content-demo") if exports("content-demo") else []
if zips:
    by_uuid, by_id, members = {}, {}, {}
    for z in zips:
        with zipfile.ZipFile(z) as f:
            export = json.loads(f.read("export.json"))
        for c in export.get("concepts") or []:
            if not c.get("retired"):
                by_uuid[c["external_id"]] = by_id[str(c["id"])] = c
        for m in export.get("mappings") or []:
            if m["map_type"] == "CONCEPT-SET" and not m.get("retired"):
                members.setdefault(str(m["from_concept_code"]), set()).add(str(m["to_concept_code"]))
    other = by_uuid.get(wanted.get("otherConceptUuid"), {}).get("id")
    for name, uuid in wanted.items():
        concept = by_uuid.get(uuid)
        if not concept:
            problems.append(f"{name}: {uuid} is not an active concept in the exports")
        elif name in SETS:
            listed = members.get(str(concept["id"]), set())
            if not {m for m in listed if m in by_id and m != str(other)}:
                problems.append(f"{name}: CIEL {concept['id']} has no loaded members, so the list is empty")
            for m in sorted(listed - set(by_id)):
                problems.append(f"{name}: member CIEL {m} is not an active concept in the exports")
            # The form adds "Other" to the allergens itself. A reaction in free text needs it in the set.
            if name == "allergyReactionUuid" and str(other) not in listed:
                problems.append(f"{name}: CIEL {concept['id']} does not offer Other")
else:
    print("NOTE: no OCL exports found, so the lists themselves were NOT checked. Pass --ocl <dir>.")

for p in problems:
    print(f"  {p}", file=sys.stderr)
if problems:
    sys.exit("FAIL: allergy lists")
print("OK: allergy lists, " + (f"checked against {len(zips)} OCL exports" if zips else "references only"))
PY
