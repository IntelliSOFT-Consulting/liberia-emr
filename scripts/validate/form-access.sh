#!/usr/bin/env bash
# Every form has a module in ModuleRecordClassifier.java, so its records follow the access matrix.
#
#   scripts/validate/form-access.sh [--base <release tag>]
#
# A form's UUID comes from its name and version, so a version bump is a new form and the old one
# stays in the database. Both must be listed. This checks:
#   1. every var.form.* variable, current and frozen;
#   2. every form the newest liberiaemr-* release shipped. With no tag, this part is skipped.
# Triage is left out: its encounter type is outside the module model.
set -euo pipefail

ROOT="${FORM_ACCESS_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}"
BASE=""
[[ "${1:-}" == "--base" ]] && BASE="${2:?--base needs a tag}"
[[ -n "$BASE" ]] || BASE="$(git -C "$ROOT" tag --list 'liberiaemr-*' --sort=-v:refname 2>/dev/null | head -n1)"

python3 - "$ROOT" "$BASE" <<'PY'
import glob, hashlib, json, re, subprocess, sys, uuid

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

source = open(f"{root}/modules/liberiaemr/api/src/main/java/org/openmrs/module/liberiaemr/"
              "moduleaccess/ModuleRecordClassifier.java", encoding="utf-8").read()
listed = set(re.findall(r'"([^"]+)"', source))
# for (int minor = 0; minor <= 14; minor++) { form(ModuleAccess.X, "name.v1-" + minor, …
for last, prefix in re.findall(r'minor <= (\d+); minor\+\+\) \{\s*form\(ModuleAccess\.\w+, "([^"]+)" \+ minor', source):
    listed |= {f"{prefix}{i}" for i in range(int(last) + 1)}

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
    sys.exit(1)
print(f"form access: {len(forms)} form variables checked"
      + (f", and {shipped} forms from {base}" if base else "; no release tag, shipped forms not checked"))
PY
