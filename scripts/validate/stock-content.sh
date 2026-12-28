#!/usr/bin/env bash
# Checks what stock management needs in order to work (LE-33).
#
#   scripts/validate/stock-content.sh [--root <dir>] [--ocl <dir of OCL export zips>]
#   scripts/validate/stock-content.sh --items <file.csv> [--prices-approved]
#
# The first form checks the content: stock locations, the alert jobs, that alerts are not emailed,
# the role names and UUIDs the module and app look up, the menu, and the blank item template. With
# the OCL exports it also checks that each list the app shows has answers.
#
# The second form checks a filled stock item file before it is imported in the application. It
# cannot tell whether an ID is the right medicine, or whether a level or price is approved.
# The rules and the reasons are in docs/metadata-specs/stock.md.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OCL=""; ITEMS=""; PRICES=no
while [[ $# -gt 0 ]]; do
  case "$1" in
    --root)  ROOT="$2";  shift 2 ;;
    --ocl)   OCL="$2";   shift 2 ;;
    --items) ITEMS="$2"; shift 2 ;;
    --prices-approved) PRICES=yes; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

python3 - "$ROOT" "$OCL" "$ITEMS" "$PRICES" <<'PY'
import csv, glob, json, os, re, sys, zipfile
import xml.etree.ElementTree as ET

root, ocl, items, prices = sys.argv[1:5]
pkgs = os.path.join(root, "content-packages")
SHARED = ["content-common", "content-liberia-national", "content-liberia-mch", "content-liberia-lab",
          "content-liberia-pharmacy", "content-liberia-opd-ipd"]
# The columns stockmanagement 3.0.0 reads, by position. It does not look at the header names.
COLUMNS = ["Drug ID", "Concept Id", "Expires", "Expiry Notice", "Category Concept Id",
           "Dispensing Unit", "Dispensing PUoM", "Pack Size for Dispensing PUoM", "Common Name",
           "Abbreviation", "Preferred Vendor", "Reorder level", "Reorder Level PUoM",
           "Purchase Price", "Purchase Price PUoM"]
problems = []

def finish(what, ok):
    for p in problems:
        print(f"  {p}", file=sys.stderr)
    if problems:
        sys.exit(f"FAIL: {what}")
    print(f"OK: {ok}")
    sys.exit(0)

def read_csv(path):
    with open(path, encoding="utf-8-sig", newline="") as f:
        return list(csv.reader(f))

# --- a filled stock item file ---
if items:
    lines = read_csv(items)
    if not lines or [h.strip() for h in lines[0]] != COLUMNS:
        problems.append("the header must be exactly: " + ",".join(COLUMNS))
        finish("stock items", "")
    seen, count = {}, 0
    for n, cells in enumerate(lines[1:], start=2):
        if not any(c.strip() for c in cells):
            continue
        count += 1
        def bad(message):
            problems.append(f"row {n}: {message}")
        if len(cells) != len(COLUMNS):
            bad(f"has {len(cells)} cells, needs {len(COLUMNS)}")
            continue
        row = {h: c.strip() for h, c in zip(COLUMNS, cells)}
        for h in ("Drug ID", "Concept Id", "Expiry Notice", "Category Concept Id", "Dispensing Unit",
                  "Dispensing PUoM", "Reorder Level PUoM", "Purchase Price PUoM"):
            if row[h] and not re.fullmatch(r"[1-9]\d*", row[h]):
                bad(f"{h} {row[h]!r} must be a whole number above 0")
        for h, zero in (("Pack Size for Dispensing PUoM", False), ("Reorder level", True), ("Purchase Price", True)):
            if row[h] and (not re.fullmatch(r"\d+(\.\d+)?", row[h]) or (not zero and float(row[h]) == 0)):
                bad(f"{h} {row[h]!r} must be a number" + ("" if zero else " above 0"))
        if bool(row["Drug ID"]) == bool(row["Concept Id"]):
            bad("needs a Drug ID or a Concept Id, and not both. The import ignores the concept of a drug")
        else:
            key = ("drug " + row["Drug ID"]) if row["Drug ID"] else ("concept " + row["Concept Id"])
            if key in seen:
                bad(f"same item as row {seen[key]}")
            seen[key] = n
        if row["Expires"].lower() not in ("yes", "no", "1", "0"):
            bad("Expires must be yes or no")
        for h in ("Dispensing Unit", "Dispensing PUoM", "Pack Size for Dispensing PUoM"):
            if not row[h]:
                bad(f"{h} is empty")
        for value, unit in (("Reorder level", "Reorder Level PUoM"), ("Purchase Price", "Purchase Price PUoM")):
            if bool(row[value]) != bool(row[unit]):
                bad(f"{value} and {unit} go together")
        if row["Purchase Price"] and prices != "yes":
            bad("has a purchase price, which billing charges to the client when there is no selling "
                "price. Leave it empty, or pass --prices-approved once the MOH or facility agrees")
    if not count:
        problems.append("the file has no items")
    finish("stock items", f"{count} stock items")

# --- the content ---
def variables(layers):
    out = {}
    for layer in layers:
        path = os.path.join(pkgs, layer, "configuration/variables.properties")
        if os.path.exists(path):
            with open(path, encoding="utf-8") as f:
                for line in f:
                    line = line.strip()
                    if line and not line.startswith("#") and "=" in line:
                        k, _, v = line.partition("=")
                        out[k.strip()] = v.strip()
    return out

def files(layer, pattern):
    return sorted(glob.glob(os.path.join(pkgs, layer, "configuration", pattern)))

# Receipts go only to a location tagged Main Store. Dispensed stock leaves the location the user
# signed in at, so the pharmacy must hold stock and be a login location.
sites = sorted(os.path.basename(p) for p in glob.glob(os.path.join(pkgs, "content-site-*")))
for site in sites:
    rows = []
    for path in files(site, "backend_configuration/locations/*.csv"):
        lines = read_csv(path)
        rows += [dict(zip(lines[0], cells)) for cells in lines[1:]]
    rows = [r for r in rows if (r.get("Void/Retire") or "").strip().lower() not in ("true", "1", "yes")]
    def tagged(tag):
        return [r["Name"] for r in rows if (r.get("Tag|" + tag) or "").strip().upper() == "TRUE"]
    if len(tagged("Main Store")) != 1:
        problems.append(f"{site}: has {len(tagged('Main Store'))} locations tagged Main Store, needs exactly one")
    holds = set(tagged("Main Store") + tagged("Main Pharmacy") + tagged("Dispensary"))
    for name in tagged("Dispensing Location"):
        if name not in holds:
            problems.append(f"{site}: {name} dispenses but cannot hold stock. Tag it Main Pharmacy or Dispensary")
        if name not in tagged("Login Location"):
            problems.append(f"{site}: {name} dispenses but is not a Login Location")

# Alerts: shown, not emailed.
settings = {}
for layer in SHARED + sites:
    for path in files(layer, "backend_configuration/globalproperties/*.xml"):
        for gp in ET.parse(path).iter("globalProperty"):
            settings[(gp.findtext("property") or "").strip()] = (gp.findtext("value") or "").strip()
if settings.get("mail.smtp_host") != "":
    problems.append("mail.smtp_host must be set, and empty. Left out, it is localhost, and expiry alerts are emailed")
for name in ("mail.smtp.host", "stockmanagement.stockOperationNotificationEmail"):
    if settings.get(name):
        problems.append(f"{name} is set, so stock messages would be emailed")
for name in ("stockmanagement.enableStockRuleJob", "stockmanagement.enableStockBatchJob"):
    if settings.get(name, "true").lower() not in ("true", "yes", "1"):
        problems.append(f"{name} is off, so its alerts never fire")

changes = os.path.join(pkgs, "content-liberia-national/configuration/backend_configuration/liquibase")
with open(os.path.join(changes, "liquibase.xml"), encoding="utf-8") as f:
    if 'file="stock-management.xml"' not in f.read():
        problems.append("liquibase.xml does not include stock-management.xml, so no alert job starts")
started = ""
for update in ET.parse(os.path.join(changes, "stock-management.xml")).findall(".//{*}update"):
    if any(c.get("name") == "start_on_startup" and c.get("valueNumeric") == "1" for c in update.findall("{*}column")):
        started += update.findtext("{*}where") or ""
for job in ("StockRuleEvaluationJob", "StockBatchExpiryJob"):
    if job not in started:
        problems.append(f"{job} is not started with the server, so its alerts never fire")

# The module finds the people to alert by role name; the app offers a stock scope by role UUID.
values = variables(SHARED)
roles = {}
for layer in SHARED:
    for path in files(layer, "backend_configuration/roles/*.csv"):
        lines = read_csv(path)
        for cells in lines[1:]:
            row = dict(zip(lines[0], cells))
            m = re.fullmatch(r"\$\{(var\.[^}]+)\}", row["Uuid"].strip())
            roles[row["Role name"].strip()] = values.get(m.group(1)) if m else row["Uuid"].strip()
for name, uuid in {"Inventory Manager": "cca4be4b-2188-11ed-9dff-507b9dea1806",
                   "Inventory Clerk": "d210eb66-2188-11ed-9dff-507b9dea1806",
                   "Inventory Dispensing": "84bdd876-4694-11ed-8109-00155dcc3fc0",
                   "Inventory Reporting": "a49be648-6b0a-11ed-93a2-806d973f13a9",
                   "Inventory Administrator": "2083fd40-3391-11ed-a667-507b9dea1806"}.items():
    if roles.get(name) != uuid:
        problems.append(f"role {name!r} must exist with UUID {uuid}, which the stock app looks for")

with open(files("content-liberia-national", "frontend_configuration/config-national.json")[0], encoding="utf-8") as f:
    slot = json.load(f)["@openmrs/esm-primary-navigation-app"]["extensionSlots"]["app-menu-slot"]
LINK = "stock-management-app-menu-item"
if LINK not in slot.get("add", []):
    problems.append("the stock app is not in the app menu")
if slot["configure"].get(LINK, {}).get("Display conditions", {}).get("privileges") != ["App: stockmanagement.dashboard"]:
    problems.append("the stock menu entry must be shown only for App: stockmanagement.dashboard")

template = read_csv(os.path.join(root, "docs/metadata-specs/templates/stock/stock-items-SITE.csv"))
if template != [COLUMNS]:
    problems.append("stock-items-SITE.csv must be the header row alone")

# --- the lists esm-stock-management-app 3.2.1 shows, by its default concepts ---
note = "lists NOT checked, pass --ocl <dir>"
zips = sorted(glob.glob(os.path.join(ocl, "*.zip"))) if ocl else \
    files("content-common", "backend_configuration/ocl/*.zip")
if ocl and not zips:
    sys.exit(f"FAIL: no OCL exports in {ocl}")
if zips:
    ids, answers = {}, {}
    for z in zips:
        with zipfile.ZipFile(z) as f:
            export = json.loads(f.read("export.json"))
        ids.update({c["external_id"]: str(c["id"]) for c in export.get("concepts") or [] if not c.get("retired")})
        for m in export.get("mappings") or []:
            if m["map_type"] in ("Q-AND-A", "CONCEPT-SET") and not m.get("retired"):
                answers.setdefault(str(m["from_concept_code"]), set()).add(str(m["to_concept_code"]))
    for name, uuid in {"item category": "8ccf6066-9297-4d76-aaf3-00aa3714d198",
                       "packing unit": "a6d438fe-05c1-4d4d-9755-c11cf6b0b3b9",
                       "dispensing unit": "162402AAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                       "source type": "937a0440-95f7-42f6-aaef-16cf611fcf10",
                       "adjustment reason": "3a9021d1-d6c1-4fc2-8e30-ca8e204e44de",
                       "stock take reason": "faa466c5-0953-4d4f-8ea7-d9a06341c3f3"}.items():
        loaded = answers.get(ids.get(uuid), set()) & set(ids.values())
        if not loaded:
            problems.append(f"{name}: {uuid} has no answers in the exports")
    note = f"lists checked against {len(zips)} OCL exports"
finish("stock content", f"stock content for {', '.join(sites)}; {note}")
PY
