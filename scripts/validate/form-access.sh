#!/usr/bin/env bash
# Every form has a module in ModuleRecordClassifier.java, so its records follow the access matrix.
#
#   scripts/validate/form-access.sh [--base <release tag>]
#
# A form's UUID comes from its name and version, so a version bump is a new form and the old one
# stays in the database. Both must be listed. This checks:
#   1. every var.form.* variable, current and frozen;
#   2. every form the newest liberiaemr-* release shipped. With no tag, this part is skipped;
#   3. each rule: its module is the one its encounter type belongs to, a current form's encounter
#      type is the one in its JSON, and its UUIDs are in liberiaemr-uuids.properties.
# It cannot see a version that came and went between two releases without a frozen variable.
# Triage is left out: its encounter type is outside the module model.
set -euo pipefail

ROOT="${FORM_ACCESS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
BASE=""
[[ "${1:-}" == "--base" ]] && BASE="${2:?--base needs a tag}"
[[ -n "$BASE" ]] || BASE="$(git -C "$ROOT" tag --list 'liberiaemr-*' --sort=-v:refname 2>/dev/null | head -n1 || true)"

python3 - "$ROOT" "$BASE" <<'PY'
import csv, glob, hashlib, json, re, subprocess, sys, uuid

root, base = sys.argv[1:3]
SEED = "794c4598-ab82-47ca-8d18-483a8abe6f4f"
# No form exists yet for Delivery Summary (validate-content.sh, PENDING_FORMS).
EXEMPT = re.compile(r"^var\.form\.(triage|triage-form\.v\d+-\d+|delivery-summary)\.uuid$")

def derive(name, version):
    b = bytearray(hashlib.md5(f"{SEED}_{name}_{version}".encode()).digest())
    b[6], b[8] = b[6] & 0x0F | 0x30, b[8] & 0x3F | 0x80
    return str(uuid.UUID(bytes=bytes(b)))

forms = {}
for path in glob.glob(f"{root}/content-packages/*/configuration/variables.properties"):
    if "/content-demo/" in path:
        continue
    for line in open(path, encoding="utf-8"):
        m = re.match(r"\s*(var\.form\.[^=\s]+)\s*=\s*([0-9a-fA-F-]{36})\s*$", line)
        if m:
            forms[m[1]] = m[2]

MODULE = f"{root}/modules/liberiaemr/api/src/main"
source = open(f"{MODULE}/java/org/openmrs/module/liberiaemr/moduleaccess/ModuleRecordClassifier.java",
              encoding="utf-8").read()
source = re.sub(r"/\*.*?\*/|//[^\n]*", "", source, flags=re.S)

# The rules, from the calls themselves: form name -> (module, encounter type variable).
rules, rule_problems = {}, []
def rule(module, name, encounter):
    if name in rules:
        rule_problems.append(f"{name} is listed twice")
    rules[name] = (module, encounter if encounter.startswith("encountertypes.") else f"encountertype.{encounter}")
for module, name, encounter in re.findall(r'form\(ModuleAccess\.(\w+), "([^"]+)", "([^"]+)"\)', source):
    rule(module, name, encounter)
# for (int minor = 0; minor <= 14; minor++) { form(ModuleAccess.X, "name.v1-" + minor, "type");
for last, module, prefix, encounter in re.findall(
        r'minor <= (\d+); minor\+\+\) \{\s*form\(ModuleAccess\.(\w+), "([^"]+)" \+ minor, "([^"]+)"\)', source):
    for i in range(int(last) + 1):
        rule(module, f"{prefix}{i}", encounter)
# for (String form : new String[] { "a", "b" }) { form(ModuleAccess.X, form, "type");
for names, module, encounter in re.findall(
        r'String form : new String\[\] \{([^}]*)\}\) \{\s*form\(ModuleAccess\.(\w+), form, "([^"]+)"\)', source):
    for name in re.findall(r'"([^"]+)"', names):
        rule(module, name, encounter)
# The same loop for an encounter type of the common layer: forms.put(uuid("form." + form), new FormRule(…));
for names, module, encounter in re.findall(
        r'String form : new String\[\] \{([^}]*)\}\) \{\s*forms\.put\(uuid\("form\." \+ form\), '
        r'new FormRule\(ModuleAccess\.(\w+), uuid\("([^"]+)"\)\)\)', source):
    for name in re.findall(r'"([^"]+)"', names):
        rule(module, name, encounter)
calls = len(re.findall(r"(?<!void )\bform\(ModuleAccess\.|new FormRule\(ModuleAccess\.", source))
read = len(re.findall(r'form\(ModuleAccess\.\w+, (?:"[^"]+"(?: \+ minor)?|form), "[^"]+"\)'
                      r'|\{\s*forms\.put\(uuid\("form\." \+ form\), new FormRule\(ModuleAccess\.\w+, uuid\("[^"]+"\)\)\)', source))
if calls != read or not rules:
    sys.exit(f"FAIL: {calls} form(...) calls in ModuleRecordClassifier.java, {read} understood. Update this script.")
listed = set(rules)

# Encounter types that belong to one module: type(ModuleAccess.X, "a", "b") and dedicatedTypes.put(...).
dedicated = {f"encountertype.{n}": m for m, names in re.findall(r'\btype\(ModuleAccess\.(\w+), ([^;]*)\);', source)
             for n in re.findall(r'"([^"]+)"', names)}
dedicated.update(re.findall(r'dedicatedTypes\.put\(uuid\("([^"]+)"\), ModuleAccess\.(\w+)\)', source))
bound = set(re.findall(r"^\s*(var\.[^=\s]+)\s*=", open(f"{MODULE}/resources/liberiaemr-uuids.properties",
                                                       encoding="utf-8").read(), re.M))
type_names = {}
for path in glob.glob(f"{root}/content-packages/*/configuration/backend_configuration/encountertypes/*.csv"):
    if "/content-demo/" not in path:
        with open(path, encoding="utf-8-sig", newline="") as f:
            for row in csv.DictReader(f):
                m = re.match(r"\$\{var\.(encountertypes?\..+)\.uuid\}$", row["Uuid"])
                if m:
                    type_names[m[1]] = row["Name"]
current = {}
for path in glob.glob(f"{root}/content-packages/*/configuration/backend_configuration/ampathforms/*.json"):
    if "/content-demo/" not in path:
        form = json.load(open(path, encoding="utf-8"))
        current[derive(form["name"], form["version"])] = form.get("encounter")
for name, (module, encounter) in sorted(rules.items()):
    if dedicated.get(encounter, module) != module:
        rule_problems.append(f"{name} is {module}, but its encounter type {encounter} is {dedicated[encounter]}")
    for key in (f"var.form.{name}.uuid", f"var.{encounter}.uuid"):
        if key not in bound:
            rule_problems.append(f"{key} is not in liberiaemr-uuids.properties")
    actual = current.get(forms.get(f"var.form.{name}.uuid"))
    if actual and type_names.get(encounter) != actual:
        rule_problems.append(f"{name} is listed with encounter type {encounter} ({type_names.get(encounter)}), "
                             f"but the form uses {actual}")

owned = {u for k, u in forms.items() if k[len("var.form."):-len(".uuid")] in listed}
problems = [f"{k} ({u})" for k, u in sorted(forms.items()) if u not in owned and not EXEMPT.match(k)]

shipped = 0
if base:
    def git(*args):
        return subprocess.run(["git", "-C", root, *args], check=True, capture_output=True, text=True).stdout
    for path in git("ls-tree", "-r", "--name-only", base, "content-packages").splitlines():
        if "/ampathforms/" not in path or not path.endswith(".json") or "/content-demo/" in path:
            continue
        form = json.loads(git("show", f"{base}:{path}"))
        if form.get("encounter") == "Triage":
            continue
        shipped += 1
        if derive(form["name"], form["version"]) not in owned:
            problems.append(f"'{form['name']}' v{form['version']}, shipped in {base}")

if problems:
    print("FAIL: forms with no module in ModuleRecordClassifier.java. List each one with the module and"
          " encounter type of its current version, and freeze an old version as a var.form.* variable:")
    print("\n".join(f"  {p}" for p in problems))
if rule_problems:
    print("FAIL: rules in ModuleRecordClassifier.java that are wrong:")
    print("\n".join(f"  {p}" for p in rule_problems))
if problems or rule_problems:
    sys.exit(1)
print(f"form access: {len(forms)} form variables checked"
      + (f", and {shipped} forms from {base}" if base else "; no release tag, shipped forms not checked"))
PY
