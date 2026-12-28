#!/usr/bin/env python3
"""Runs the stock expiry and low-stock jobs now, and lists the stock alerts they made (LE-33).

  STOCK_PASSWORD=... qa/api/stock/fire-stock-alerts.py --base-url https://localhost --user USER \
      --expect-expiry BATCH_NO --expect-low ITEM_NAME [--allow-host HOST] [--cacert FILE]

First put the test stock in by hand, as docs/metadata-specs/stock.md ("Showing an alert") says. The
account must be a super user. It refuses any host but localhost unless you pass --allow-host: the
jobs write alerts, so use a training or UAT server. Nothing is emailed.

It exits non-zero when an expected alert is missing. Repeat a test with a NEW batch number, because
a batch is alerted once, and after the rule's notification frequency has passed.
"""
import argparse
import base64
import json
import os
import ssl
import sys
import urllib.error
import urllib.parse
import urllib.request

JOBS = ["Stock Batch Expiry Job", "Stock Rules Evaluation Job"]


def call(args, path, body=None):
    token = base64.b64encode(f"{args.user}:{os.environ['STOCK_PASSWORD']}".encode()).decode()
    request = urllib.request.Request(
        args.base_url.rstrip("/") + "/openmrs/ws/rest/v1/" + path,
        data=None if body is None else json.dumps(body).encode(),
        headers={"Authorization": "Basic " + token, "Accept": "application/json",
                 "Content-Type": "application/json"})
    # Always verified: pass a self-signed test certificate with --cacert.
    context = ssl.create_default_context(cafile=args.cacert)
    with urllib.request.urlopen(request, context=context, timeout=120) as response:
        return json.loads(response.read() or b"{}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--user", required=True)
    parser.add_argument("--expect-expiry", metavar="BATCH_NO")
    parser.add_argument("--expect-low", metavar="ITEM_NAME")
    parser.add_argument("--allow-host")
    parser.add_argument("--cacert")
    args = parser.parse_args()

    host = urllib.parse.urlparse(args.base_url).hostname
    if host not in ("localhost", "127.0.0.1", args.allow_host):
        sys.exit(f"refusing {host}: pass --allow-host {host} if it is a training or UAT server")
    if "STOCK_PASSWORD" not in os.environ:
        sys.exit("set STOCK_PASSWORD to the account's password")

    try:
        for job in JOBS:
            call(args, "taskaction", {"action": "runtask", "tasks": [job]})
            print(f"ran {job}")
        alerts, start = [], 0
        while True:
            page = call(args, f"alert?v=default&limit=50&startIndex={start}")
            alerts += [a["text"] for a in page["results"]]
            if not any(link.get("rel") == "next" for link in page.get("links", [])):
                break
            start += 50
    except urllib.error.HTTPError as e:
        sys.exit(f"FAIL: {e.code} from {e.url}")

    expiry = [t for t in alerts if t.startswith("Batch ")]
    low = [t for t in alerts if t.startswith("Stock alert: ")]
    for text in expiry + low:
        print("  " + text)
    failed = False
    for kind, texts, prefix in (("expiry", expiry, args.expect_expiry and f"Batch {args.expect_expiry} for "),
                                ("low-stock", low, args.expect_low and f"Stock alert: {args.expect_low} at ")):
        if prefix:
            found = any(t.startswith(prefix) for t in texts)
            failed |= not found
            print(("PASS " if found else "FAIL ") + f"{kind} alert")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
