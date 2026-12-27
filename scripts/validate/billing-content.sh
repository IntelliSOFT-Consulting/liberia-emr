#!/usr/bin/env bash
# Checks the billing content a facility or central build would load (LE-34).
#
#   scripts/validate/billing-content.sh [--root <dir>]
#
# Compares the shared layers with each site, and with central, as a build does. The rules and the
# reasons are in docs/metadata-specs/billing.md. A build with no prices at all is valid.
# The demo layer is vendored and is not checked. That a price is APPROVED cannot be checked here.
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

root = sys.argv[1]
pkgs = os.path.join(root, "content-packages")
CHAIN = ["content-common", "content-liberia-national", "content-liberia-mch", "content-liberia-lab",
         "content-liberia-pharmacy", "content-liberia-opd-ipd"]
# The headers Initializer 2.12.0 reads. It ignores any other header without a word.
HEADERS = {
    "paymentmodes": ["uuid", "void/retire", "name", "attributes"],
    "cashpoints": ["uuid", "void/retire", "name", "description", "location"],
    "billableservices": ["uuid", "void/retire", "service name", "short name", "concept",
                         "service type", "service status"],
    "cashieritemprices": ["uuid", "void/retire", "name", "price", "payment mode", "stock item",
                          "billable service"],
}
REQUIRED = {
    "paymentmodes": ["name"],
    "cashpoints": ["name", "location"],
    "billableservices": ["service name", "concept", "service type"],
    "cashieritemprices": ["name", "price", "payment mode"],
}
problems = []

def add(message):
    if message not in problems:   # a shared file is read once per composition
        problems.append(message)

def variables(layers):
    out = {}
    for layer in layers:
        path = os.path.join(pkgs, layer, "configuration/variables.properties")
        if os.path.exists(path):
            for line in open(path, encoding="utf-8"):
                line = line.strip()
                if line and not line.startswith("#") and "=" in line:
                    k, _, v = line.partition("=")
                    out[k.strip()] = v.strip()
    return out

def resolve(text, values):
    return re.sub(r"\$\{(var\.[^}]+)\}", lambda m: values.get(m.group(1), m.group(0)), text)

def read(layers, domain, values):
    """The rows of a domain that are not retired, resolved, each with where it came from."""
    rows, seen = [], {}
    for layer in layers:
        for path in sorted(glob.glob(os.path.join(
                pkgs, layer, "configuration/backend_configuration", domain, "*.csv"))):
            rel = os.path.relpath(path, root)
            with open(path, encoding="utf-8", newline="") as f:
                lines = list(csv.reader(f))
            header = [h.strip().lower() for h in lines[0]] if lines else []
            for h in header:
                if h not in HEADERS[domain] and not h.startswith("_"):
                    add(f"{rel}: Initializer does not read the column {h!r}")
            for n, cells in enumerate(lines[1:], start=2):
                raw = dict(zip(header, (c.strip() for c in cells)))
                where = f"{rel}:{n}"
                if not re.fullmatch(r"\$\{var\.[^}]+\}", raw.get("uuid", "")):
                    add(f"{where}: Uuid must be a ${{var.*}} reference")
                row = {k: resolve(v, values) for k, v in raw.items()}
                if any("${var." in v for v in row.values()):
                    add(f"{where}: uses a variable these layers do not declare")
                uuid = row.get("uuid", "").lower()
                if uuid in seen:
                    add(f"{where}: same Uuid as {seen[uuid]}")
                seen[uuid] = where
                if row.get("void/retire", "").lower() in ("true", "1", "yes"):
                    continue
                for h in REQUIRED[domain]:
                    if not row.get(h):
                        add(f"{where}: {h!r} is empty")
                rows.append((where, uuid, row, raw))
    return rows

def config(layer):
    out = {}
    for path in sorted(glob.glob(os.path.join(
            pkgs, layer, "configuration/frontend_configuration/*.json"))):
        with open(path, encoding="utf-8") as f:
            out.update(json.load(f).get("@openmrs/esm-billing-app") or {})
    return out

def check(terminal, is_site):
    layers = CHAIN + [terminal]
    values = variables(layers)

    modes = {u: r["name"] for _, u, r, _ in read(layers, "paymentmodes", values)}
    for name in ("Cash", "Mobile Money"):
        if list(modes.values()).count(name) != 1:
            add(f"{terminal}: needs exactly one payment mode named {name!r}")

    prices = {}
    services = read(layers, "billableservices", values)
    active = {u for _, u, _, _ in services}
    for where, _, row, _ in read(layers, "cashieritemprices", values):
        price = row.get("price", "")
        if not re.fullmatch(r"\d+(\.\d{1,2})?", price) or float(price) == 0:
            add(f"{where}: price {price!r} must be a number above 0, digits and at most two "
                "decimals. A free service has no billable service")
        mode, service = row.get("payment mode", "").lower(), row.get("billable service", "").lower()
        if mode not in modes:
            add(f"{where}: the payment mode is not loaded by {terminal}")
        if row.get("stock item"):
            add(f"{where}: a stock item is made in the application, so a clean install cannot load "
                "its price")
        elif service not in active:
            add(f"{where}: the billable service is not loaded by {terminal}")
        elif (service, mode) in prices:
            add(f"{where}: same service and payment mode as {prices[service, mode]}")
        else:
            prices[service, mode] = where

    concepts = {}
    for where, uuid, row, raw in services:
        if row.get("service status", "").upper() not in ("", "ENABLED", "DISABLED"):
            add(f"{where}: Service Status must be Enabled or Disabled")
        for h in ("concept", "service type"):
            # An unknown name is dropped with only a log line, and the service loads without it.
            if raw.get(h) and not re.fullmatch(r"\$\{var\.concept\.[^}]+\}", raw[h]):
                add(f"{where}: {h!r} must be a ${{var.concept.*}} reference, not a name")
        if row.get("service status", "").upper() == "DISABLED":
            continue
        if uuid not in {s for s, _ in prices}:
            add(f"{where}: enabled without a price at {terminal}. It would be billed at 0, and a "
                "bill of 0 cannot be paid or closed")
        concept = row.get("concept", "").lower()
        if concept in concepts:
            add(f"{where}: same concept as {concepts[concept]}. An order would be billed as either")
        concepts[concept] = where

    if not is_site:
        return
    points = read(layers, "cashpoints", values)
    if len(points) != 1:
        add(f"{terminal}: has {len(points)} cash points, needs exactly one. The module puts the bill "
            "for an order on the first it finds")
        return
    where, uuid, row, _ = points[0]
    places = set()
    for path in glob.glob(os.path.join(
            pkgs, terminal, "configuration/backend_configuration/locations/*.csv")):
        for loc in csv.DictReader(open(path, encoding="utf-8", newline="")):
            places |= {loc["Name"].strip().lower(), resolve(loc["Uuid"].strip(), values).lower()}
    if row.get("location", "").lower() not in places:
        add(f"{where}: {row.get('location')!r} is not a location of {terminal}")
    used = (config(terminal).get("postBilledItems") or {}).get("cashPoint", "")
    if resolve(used, values).lower() != uuid:
        add(f"{terminal}: config-site.json does not name the site's cash point in "
            "postBilledItems.cashPoint")

sites = sorted(os.path.basename(p) for p in glob.glob(os.path.join(pkgs, "content-site-*")))
for site in sites:
    check(site, True)
check("content-central", False)

for layer in CHAIN + sites + ["content-central"]:
    if (config(layer).get("postBilledItems") or {}).get("cashier"):
        add(f"{layer}: postBilledItems.cashier puts one person's name on every bill. Leave it out: "
            "the server then uses the signed-in cashier")

currency = config("content-liberia-national").get("defaultCurrency")
symbol = None
for path in glob.glob(os.path.join(
        pkgs, "content-liberia-national/configuration/backend_configuration/globalproperties/*.xml")):
    for gp in ET.parse(path).iter("globalProperty"):
        if (gp.findtext("property") or "").strip() == "billing.currencySymbol":
            symbol = (gp.findtext("value") or "").strip()
if not currency or currency != symbol:
    add(f"the screen shows {currency!r} (defaultCurrency) and the receipt {symbol!r} "
        "(billing.currencySymbol)")

for domain in ("billableservices", "cashieritemprices"):
    path = os.path.join(root, "docs/metadata-specs/templates/fee-schedule", f"{domain}-SITE.csv")
    with open(path, encoding="utf-8", newline="") as f:
        lines = list(csv.reader(f))
    # Prices for stock items cannot be loaded, so the template leaves that column out.
    want = [h for h in HEADERS[domain] if h != "stock item"]
    if len(lines) != 1 or [h.strip().lower() for h in lines[0]] != want:
        add(f"{os.path.relpath(path, root)}: must be the header row alone: {', '.join(want)}")

for p in problems:
    print(f"  {p}", file=sys.stderr)
if problems:
    sys.exit("FAIL: billing content")
print(f"OK: billing content for {', '.join(sites)} and content-central")
PY
