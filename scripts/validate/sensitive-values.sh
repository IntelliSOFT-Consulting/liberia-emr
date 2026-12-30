#!/usr/bin/env bash
# Checks the sensitive value rules of every content package (docs/adr/0016-sensitive-values.md).
#
#   scripts/validate/sensitive-values.sh
#
# On a server, rules that cannot be used hide every value. This finds them before a build:
#   1. each layer sets only its own switch and its own rules, and never the administrator's settings;
#   2. the rules are JSON with known lists, and every entry is a variable of the right kind, not a UUID;
#   3. every variable is declared for the layer, and other content of a layer it can see uses it, so a
#      rule cannot name something that is never loaded;
#   4. the national switch is off, and no role holds the privilege.
# It cannot tell whether the list is right. The clinical team and the MOH decide that.
set -euo pipefail

ROOT="${SENSITIVE_VALUES_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"

python3 - "$ROOT" <<'PY'
import glob, json, os, re, sys
import xml.etree.ElementTree as ET

root = sys.argv[1]
PREFIX = "liberiaemr.sensitiveValues."
KINDS = {"questions": "concept", "answers": "concept", "encounterTypes": "encountertype",
         "visitTypes": "visittype", "programs": "program", "forms": "form"}
SHARED = ["common", "liberia-national", "liberia-mch", "liberia-lab", "liberia-pharmacy", "liberia-opd-ipd"]
problems, seen, rules = [], {}, 0

def package(layer):
    return f"{root}/content-packages/content-{layer}/configuration"

def visible(layer):
    return SHARED if layer in SHARED else SHARED + [layer]

def declared(layer):
    names = set()
    for one in visible(layer):
        path = f"{package(one)}/variables.properties"
        if os.path.exists(path):
            names |= set(re.findall(r"(?m)^\s*(var\.[^=\s]+)\s*=", open(path, encoding="utf-8").read()))
    return names

def used(layer):
    names = set()
    for one in visible(layer):
        for path in glob.glob(f"{package(one)}/backend_configuration/**/*", recursive=True):
            if path.endswith((".csv", ".json")) and "/roles/" not in path:
                names |= set(re.findall(r"\$\{(var\.[^}]+)\}", open(path, encoding="utf-8").read()))
    return names

for path in sorted(glob.glob(f"{root}/content-packages/*/configuration/backend_configuration/globalproperties/*.xml")):
    layer = re.search(r"/content-packages/content-([^/]+)/", path)[1]
    where = os.path.relpath(path, root)
    own = {"liberia-national": "national"}.get(layer, layer.replace("site-", "", 1) if layer.startswith("site-") else layer)
    switch = "enabled.national" if own == "national" else "enabled.site"
    for item in ET.parse(path).iter("globalProperty"):
        name, value = (item.findtext("property") or "").strip(), item.findtext("value") or ""
        if not name.lower().startswith(PREFIX.lower()):
            continue
        key = name[len(PREFIX):]
        if name in seen and layer in SHARED:
            problems.append(f"{where}: {name} is also in {seen[name]}")
        seen[name] = where
        if key == switch and (own == "national" or layer.startswith("site-") or layer == "central"):
            if value.strip() not in ("true", "false"):
                problems.append(f"{where}: {name} is '{value}', not true or false")
            if own == "national" and value.strip() != "false":
                problems.append(f"{where}: the national switch must be off")
            continue
        if key != f"rules.{own}":
            problems.append(f"{where}: a {layer} package may set {PREFIX}{switch} and {PREFIX}rules.{own}, not {name}")
            continue
        try:
            lists = json.loads(value)
            assert isinstance(lists, dict)
        except (ValueError, AssertionError):
            problems.append(f"{where}: {name} is not a JSON object")
            continue
        rules += 1
        known, loaded = declared(layer), used(layer)
        for kind, entries in lists.items():
            if kind == "comment":
                continue
            if kind not in KINDS or not isinstance(entries, list):
                problems.append(f"{where}: '{kind}' is not a list the module knows")
                continue
            for entry in entries:
                match = re.fullmatch(r"\$\{(var\.[^}]+)\}", str(entry))
                if not match:
                    problems.append(f"{where}: {kind} has '{entry}', which is not a ${{var.*}} variable")
                elif match[1] not in known:
                    problems.append(f"{where}: {match[1]} is not declared for this layer")
                elif not match[1].startswith(f"var.{KINDS[kind]}."):
                    problems.append(f"{where}: {match[1]} is in {kind}, which takes var.{KINDS[kind]}.*")
                elif match[1] not in loaded:
                    problems.append(f"{where}: {match[1]} is declared, but no content that this layer loads uses it")

if not any(name == f"{PREFIX}rules.national" for name in seen):
    problems.append("the national rules are missing")
for path in glob.glob(f"{root}/content-packages/*/configuration/backend_configuration/roles/*.csv"):
    if re.search(r"View Sensitive Values|privilege\.view-sensitive-values", open(path, encoding="utf-8").read()):
        problems.append(f"{os.path.relpath(path, root)}: no role holds View Sensitive Values until the MOH names them")

for problem in problems:
    print(f"FAIL {problem}")
if problems:
    sys.exit(1)
print(f"OK   {rules} set(s) of sensitive value rules")
PY
