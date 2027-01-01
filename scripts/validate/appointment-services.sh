#!/usr/bin/env bash
# Checks the appointment service that a next-visit date on a form books (LE-16).
#
#   scripts/validate/appointment-services.sh [--root <dir>]
#
# Every encounter type and service named must exist and be active, and a published form must use it.
# Every published form that books must be decided on: mapped, or on the list below. The table and the
# reasons are in docs/metadata-specs/appointments.md, section 4. The demo layer is not checked.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --root) ROOT="$2"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

python3 - "$ROOT" <<'PY'
import csv, glob, json, os, re, sys
import xml.etree.ElementTree as ET

CONFIG = os.path.join(sys.argv[1], "content-packages/*/configuration")
MAP = "liberiaemr.appointmentServiceByEncounterType"
CONCEPT = "liberiaemr.nextContactDateConceptUuid"

# Encounter types whose forms book the default service, Outpatient Department, on purpose.
# Family Planning Visit is here for now: its date is a repeat pregnancy test, and its service would show.
DEFAULT = {"Consultation", "Inpatient Note", "Sick Child Assessment", "Nutrition Admission",
           "Family Planning Visit"}
# The service is shown on lists that other staff read, so these never book one that tells the reason.
SENSITIVE = {"Cervical and Breast Cancer Screening", "HIV Testing", "HIV Care Visit", "SRH Visit"}

problems = []


def files(pattern):
    return [f for f in sorted(glob.glob(os.path.join(CONFIG, pattern), recursive=True))
            if "/content-demo/" not in f]


variables = {}
for f in files("variables.properties"):
    for line in open(f, encoding="utf-8"):
        if "=" in line and not line.startswith("#"):
            key, value = line.strip().split("=", 1)
            variables[key] = value


def resolve(text):
    return re.sub(r"\$\{([^}]+)\}", lambda m: variables.get(m[1], m[0]), (text or "").strip())


def active(domain):
    """uuid to name, without what is retired in any layer."""
    found, retired = {}, set()
    for f in files(f"backend_configuration/{domain}/*.csv"):
        with open(f, newline="", encoding="utf-8") as fh:
            for row in csv.DictReader(fh):
                row = {(k or "").lower(): v for k, v in row.items()}
                uuid = resolve(row.get("uuid"))
                if (row.get("void/retire") or "").strip().lower() == "true":
                    retired.add(uuid)
                elif uuid:
                    found[uuid] = row["name"].strip()
    return {uuid: name for uuid, name in found.items() if uuid not in retired}


types, services = active("encountertypes"), active("appointmentservicedefinitions")

settings = {MAP: [], CONCEPT: []}
for f in files("backend_configuration/globalproperties/*.xml"):
    for gp in ET.parse(f).findall("./globalProperties/globalProperty"):
        name = (gp.findtext("property") or "").strip()
        if name in settings:
            settings[name].append(resolve(gp.findtext("value")))
for name, values in settings.items():
    if len(values) != 1:
        problems.append(f"{name} must be set once, found {len(values)}")


def once(pairs):
    keys = [key for key, _ in pairs]
    for key in sorted({key for key in keys if keys.count(key) > 1}):
        problems.append(f"{MAP} names {types.get(key, key)} twice")
    return dict(pairs)


mapping = {}
if settings[MAP]:
    try:
        mapping = json.loads(settings[MAP][0], object_pairs_hook=once)
        if not isinstance(mapping, dict):
            raise ValueError("not an object")
    except ValueError as e:
        mapping = {}
        problems.append(f"{MAP} must be a JSON object of encounter type to service: {e}")


def concepts(node):
    if isinstance(node, dict):
        if isinstance(node.get("questionOptions"), dict):
            yield resolve(node["questionOptions"].get("concept"))
        for value in node.values():
            yield from concepts(value)
    elif isinstance(node, list):
        for value in node:
            yield from concepts(value)


# The encounter types of the published forms that save the concept which books, with those forms.
booking = {}
for f in files("backend_configuration/ampathforms/**/*.json"):
    with open(f, encoding="utf-8") as fh:
        form = json.load(fh)
    if form.get("published") and not form.get("retired") and settings[CONCEPT] \
            and settings[CONCEPT][0] in concepts(form.get("pages")):
        kind = resolve(form.get("encounter") or form.get("encounterType"))
        booking.setdefault(types.get(kind, kind), []).append(form["name"])

mapped = set()
for uuid, service in mapping.items():
    name = types.get(uuid)
    if name is None:
        problems.append(f"{MAP}: {uuid} is not an active encounter type")
        continue
    mapped.add(name)
    if service not in services:
        problems.append(f"{MAP}: {service} for {name} is not an active appointment service")
    if name in SENSITIVE:
        problems.append(f"{MAP}: {name} must stay on the default service, which does not tell the reason")
    elif name in DEFAULT:
        problems.append(f"{MAP}: {name} is listed in this script as booking the default service")
    if name not in booking:
        problems.append(f"{MAP}: no published form of {name} has a date that books an appointment")
for name in sorted(set(booking) - mapped - DEFAULT - SENSITIVE):
    problems.append(f"{', '.join(booking[name])}: decide which service {name} books, in {MAP} or in this script")

for p in problems:
    print(f"FAIL: {p}", file=sys.stderr)
if problems:
    sys.exit(1)
for uuid, service in mapping.items():
    print(f"  {', '.join(booking[types[uuid]])}: {services[service]}")
print("appointment services: every form that books has a service")
PY
