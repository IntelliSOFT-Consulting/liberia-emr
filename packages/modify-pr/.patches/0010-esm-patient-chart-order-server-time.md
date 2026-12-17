# Patch sidecar: orders use the server's clock

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-patient-chart` |
| Upstream PR | https://github.com/openmrs/openmrs-esm-patient-chart/pull/3507 (merged; same fix for 12.3.4) |
| Component version patched | `@openmrs/esm-patient-orders-app` and `@openmrs/esm-patient-medications-app` `12.3.4` (pinned in `distribution/distro.properties`) |
| Why not configuration | No setting controls it. The order basket sends `new Date()` as the encounter time, and the drug order form sends it as the start date. |
| Removal condition | Bump both apps to a release that contains #3507. Then delete this file, `distribution/frontend/patch-order-server-time.cjs`, its test, and the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`. |
| Owner | `@muta-jonathan` |

## What the patch does

An order that starts today is sent without a date, so the server stamps the encounter and the order with its own clock.
A start date on another day is sent as chosen.

- Order basket (orders app, chunk `8140.js`): the encounter time is sent only when a drug order starts on an earlier day.
- Drug order payload (both apps, chunks `9070.js`, `6195.js` and `main.js`): no `dateActivated` for a same-day start.

The build fails if an anchor count differs from the pinned 12.3.4 bundles, or if the patch runs twice.
Run the tests with `node --test distribution/frontend/patch-order-server-time.test.cjs`.
