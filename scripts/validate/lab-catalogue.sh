#!/usr/bin/env bash
# Checks the laboratory test catalogue and the results viewer groups (LE-30).
#
#   scripts/validate/lab-catalogue.sh [--root <dir>] [--ocl <dir of OCL export zips>]
#
# Always: every member is a ${var.*} declared for the lab layer, no set lists a concept twice,
# config-lab.json names sets that exist, everything orderable has a place in the results viewer,
# and the tests the indicators read are orderable. A member that is not a CIEL concept has a row in
# an earlier layer's concepts/ CSV that the result form can use, loaded before the sets.
#
# With the OCL exports: every member exists under the CIEL id its variable names, is not retired,
# and can hold a result in the lab app's result form; a coded test needs answers, and a panel
# needs members that are not themselves panels (the form drops results nested deeper). Without
# --ocl it uses content-common's ocl/*-common.zip if fetched, and says so when it cannot check.
#
# Only the *-common.zip exports are read by default: those load on every build, while the
# lib-*-ciel exports need a token. One missing member makes Initializer reject the whole set.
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
lab = os.path.join(pkgs, "content-liberia-lab", "configuration")
CSV = os.path.join(lab, "backend_configuration/concepts/lab_convsets-lab.csv")
CATALOGUE = "var.concept.lab.test-catalogue.uuid"

# Result concepts of sp_mamba_fact_malaria_lab_result.sql that a clinician must be able to order.
# It also reads 168988, 164364 and 1458: docs/metadata-specs/lab.md says why those are not here.
INDICATOR_TESTS = ["1643", "32", "1006", "790", "857", "161132", "160912", "887"]

problems = []

# The layers loaded before lab, then lab: a later one overrides. A variable only a later layer
# declares would resolve in the build, but lab must not depend on it.
variables = {}
for layer in ("content-common", "content-liberia-national", "content-liberia-mch", "content-liberia-lab"):
    with open(os.path.join(pkgs, layer, "configuration/variables.properties"), encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line and not line.startswith("#") and "=" in line:
                k, _, v = line.partition("=")
                variables[k.strip()] = v.strip()

def token(text):
    m = re.fullmatch(r"\$\{(var\.[^}]+)\}", text.strip())
    return m.group(1) if m else None

sets = {}      # set variable -> [(member variable, uuid)]
set_names = []
with open(CSV, encoding="utf-8", newline="") as f:
    for row in csv.DictReader(f):
        key = token(row["Uuid"])
        if not key or key not in variables:
            problems.append(f"set {row['Uuid']!r}: not a declared variable")
            continue
        set_names.append((key, row["Fully specified name:en"]))
        members = []
        for m in row["Members"].split(";"):
            mk = token(m)
            if not mk:
                problems.append(f"{key}: member {m!r} is not a ${{var.*}} reference")
            elif mk not in variables:
                problems.append(f"{key}: member {mk} is not declared by common, national, mch or lab")
            elif variables[mk] in [u for _, u in members]:
                problems.append(f"{key}: member {mk} is listed twice")
            else:
                members.append((mk, variables[mk]))
        sets[key] = members

with open(os.path.join(lab, "frontend_configuration/config-lab.json"), encoding="utf-8") as f:
    app = json.load(f)["@openmrs/esm-patient-tests-app"]
orderable = [token(c) for c in app["orders"]["labOrderableConcepts"]]
viewer = [token(c["conceptUuid"]) for c in app["resultsViewerConcepts"]]
if orderable != [CATALOGUE]:
    problems.append(f"config-lab.json: labOrderableConcepts is {orderable}, expected only {CATALOGUE}")
for s in orderable + viewer:
    if s not in sets:
        problems.append(f"config-lab.json: {s} is not a set in {os.path.basename(CSV)}")
if set(sets) - set(orderable + viewer):
    problems.append(f"sets no configuration uses: {sorted(set(sets) - set(orderable + viewer))}")

catalogue = sets.get(CATALOGUE, [])
have = {u for _, u in catalogue}
for cid in INDICATOR_TESTS:
    if cid.ljust(36, "A") not in have:
        problems.append(f"CIEL {cid} feeds an indicator and is not orderable")
shown = {u for s in viewer for _, u in sets.get(s, [])}

# Local tests: rows of these layers' own concepts/ CSVs. Initializer loads the files by _order,
# those without one last.
def order_of(path):
    with open(path, encoding="utf-8-sig", newline="") as f:
        header = next(csv.reader(f), [])
    return next((int(h.split(":")[1]) for h in header if h.lower().startswith("_order:")), 2**31 - 1)

rows = {}      # uuid -> (file, _order, row)
for layer in ("content-common", "content-liberia-national", "content-liberia-mch", "content-liberia-lab"):
    for path in sorted(glob.glob(os.path.join(pkgs, layer, "configuration/backend_configuration/concepts/*.csv"))):
        order = order_of(path)
        with open(path, encoding="utf-8-sig", newline="") as f:
            for row in csv.DictReader(f):
                u = (row.get("Uuid") or "").strip()
                rows[variables.get(token(u), u)] = (os.path.basename(path), order, row)

local_answers = {}   # uuid of a local coded test -> uuids of its answers
for key, members in sets.items():
    for mk, u in members:
        if mk.startswith("var.concept.ciel."):
            continue
        where = f"{key} -> {mk}"
        if u not in rows:
            problems.append(f"{where}: no row in a concepts/ CSV of common, national, mch or lab")
            continue
        name, order, row = rows[u]
        if order >= order_of(CSV):
            problems.append(f"{where}: {name} does not load before {os.path.basename(CSV)}")
        if (row.get("Void/Retire") or "").strip().lower() == "true":
            problems.append(f"{where}: retired in {name}")
        if row["Data class"].strip() != "Test":
            problems.append(f"{where}: class {row['Data class']} is not orderable")
        kind = row["Data type"].strip()
        if kind not in ("Numeric", "Coded", "Text"):
            problems.append(f"{where}: {kind}, which the result form cannot record")
        elif kind == "Coded":
            listed = [a.strip() for a in (row.get("Answers") or "").split(";") if a.strip()]
            if not listed:
                problems.append(f"{where}: coded, with no answers in {name}")
            local_answers[u] = {variables.get(token(a), a) for a in listed}
        if key == CATALOGUE and u not in shown:
            problems.append(f"orderable but in no results group: {mk}")

if ocl:
    zips = sorted(glob.glob(os.path.join(ocl, "*.zip")))
    if not zips:
        sys.exit(f"FAIL: no OCL exports in {ocl}")
else:
    zips = sorted(glob.glob(os.path.join(pkgs, "content-common/configuration/backend_configuration/ocl/*-common.zip")))

# Demo-only dictionaries, which a production build does not load.
zips = [z for z in zips if not any(d in os.path.basename(z)
                                   for d in ("DemoQueueConcepts", "DemoPrograms", "GenericDemoForm"))]

if zips:
    concepts, by_id, children, answers, names = {}, {}, {}, {}, {}
    for z in zips:
        with zipfile.ZipFile(z) as f:
            export = json.loads(f.read("export.json"))
        for c in export.get("concepts") or []:
            concepts[c["external_id"]] = c
            by_id[str(c["id"])] = c
            for n in c.get("names") or []:
                if n.get("name_type") == "FULLY_SPECIFIED" and n.get("locale") == "en":
                    names[n["name"].strip().casefold()] = c["external_id"]
        for m in export.get("mappings") or []:
            target = {"CONCEPT-SET": children, "Q-AND-A": answers}.get(m.get("map_type"))
            if target is not None and not m.get("retired"):
                target.setdefault(str(m["from_concept_code"]), set()).add(str(m["to_concept_code"]))

    def leaves(cid):
        kids = children.get(cid)
        return {cid} if not kids else set().union(*(leaves(k) for k in kids))

    def check_result(where, c):
        cid = str(c["id"])
        if c.get("retired"):
            problems.append(f"{where}: CIEL {cid} is retired")
        if c["datatype"] not in ("Numeric", "Coded", "Text"):
            problems.append(f"{where}: CIEL {cid} is {c['datatype']}, which the result form cannot record")
        elif c["datatype"] == "Coded":
            known = [a for a in answers.get(cid, ()) if a in by_id]
            if not known:
                problems.append(f"{where}: coded CIEL {cid} has no loaded answers")

    for key, members in sets.items():
        for mk, u in members:
            where = f"{key} -> {mk}"
            c = concepts.get(u)
            if u in rows and not mk.startswith("var.concept.ciel."):
                for a in sorted(local_answers.get(u, ())):
                    if a not in concepts and a not in rows:
                        problems.append(f"{where}: answer {a} is in no export and no concepts/ CSV")
                continue
            if not c:
                problems.append(f"{where}: {u} is not in the exports")
                continue
            cid = str(c["id"])
            m = re.fullmatch(r"var\.concept\.ciel\.(\d+)\.uuid", mk)
            if m and m.group(1) != cid:
                problems.append(f"{where}: {u} is CIEL {cid}")
            if c["concept_class"] not in ("Test", "LabSet"):
                problems.append(f"{where}: class {c['concept_class']} is not orderable")
            if c["concept_class"] == "LabSet":
                if c.get("retired"):
                    problems.append(f"{where}: CIEL {cid} is retired")
                if not children.get(cid):
                    problems.append(f"{where}: panel CIEL {cid} has no members")
                for k in sorted(children.get(cid, ())):
                    if children.get(k):
                        problems.append(f"{where}: panel member CIEL {k} is itself a panel")
                    elif k not in by_id:
                        problems.append(f"{where}: panel member CIEL {k} is not in the exports")
                    else:
                        check_result(where, by_id[k])
            else:
                check_result(where, c)

    def expand(us):
        return set().union(set(), *(leaves(str(concepts[u]["id"])) for u in us if u in concepts))

    # A concepts/ row replaces a numeric concept's units, limits and decimals, blank or not.
    # Initializer applies it after OCL. A warning, because the row belongs to another package.
    tested = {by_id[i]["external_id"] for i in expand(have) if i in by_id and by_id[i]["datatype"] == "Numeric"}
    for path in sorted(glob.glob(os.path.join(pkgs, "*/configuration/backend_configuration/concepts/*.csv"))):
        if "content-demo" in path:
            continue
        with open(path, encoding="utf-8-sig", newline="") as f:
            for row in csv.DictReader(f):
                u = (row.get("Uuid") or "").strip()
                u = variables.get(token(u), u)
                if u in tested and (concepts[u].get("extras") or {}).get("allow_decimal") \
                        and (row.get("Allow decimals") or "").strip().lower() not in ("yes", "true", "1"):
                    print(f"WARNING: {os.path.basename(path)} redefines CIEL {concepts[u]['id']} without "
                          "'Allow decimals': the result form will refuse a decimal result")

    hidden = expand(have) - expand(shown)
    seen = {}
    for s in viewer:
        for leaf in expand({u for _, u in sets.get(s, [])}):
            if leaf in seen:
                problems.append(f"CIEL {leaf} is in two results groups: {seen[leaf]} and {s}")
            seen[leaf] = s
    if hidden:
        problems.append(f"orderable but in no results group: CIEL {sorted(hidden)}")
    for key, name in set_names:
        if names.get(name.strip().casefold(), variables[key]) != variables[key]:
            problems.append(f"{key}: the name {name!r} belongs to a loaded concept")
else:
    # Hb, Hct, WBC and RBC are shown inside the blood count panel, which only the exports reveal.
    print("NOTE: no OCL exports found, so concept existence, class, datatype, answers and")
    print("      results-viewer coverage were NOT checked. Pass --ocl <dir>.")

for p in problems:
    print(f"  {p}", file=sys.stderr)
if problems:
    sys.exit("FAIL: laboratory catalogue")
print(f"OK: laboratory catalogue, {len(catalogue)} orderable, {len(viewer)} results groups, "
      + (f"checked against {len(zips)} OCL exports" if zips else "references only"))
PY
