# Patch sidecar — esm-billing-app cancelled payments

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-billing-app` |
| Upstream PR | **TODO** — not opened yet. The rule is general and could go upstream. |
| Component version patched | `@openmrs/esm-billing-app` `1.3.1` (pinned in `distribution/distro.properties`) |
| Why not configuration | No configuration key decides which payments of a bill are added up. |
| Removal condition | Bump `@openmrs/esm-billing-app` to a release whose `mapBillProperties` leaves out voided payments. Then delete this file, `distribution/frontend/patch-billing-cancelled-payments.cjs`, its test, and the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`. |
| Owner | Ken Omondi, until another is named |

## What goes wrong (LE-693)

The bill page adds up and lists every payment that the server sends, also a voided one. After a payment is cancelled, the bill still shows it as tendered, the amount due stays 0 and the payment form is closed. The right payment cannot be entered on the bill.

## What the patch does

`mapBillProperties`, which prepares a bill for the pages, leaves out voided payments. The amount tendered, the amount due, the list of payments and the printed invoice all read from there. A cancelled payment is shown on the *End of day takings* page, with the reason.

The PDF receipt is made on the server and is not changed.

## Build safety

- The sum must be found once in each of two files, `990.js` and `main.js`. Anything else fails the build before any write.
- The lock comment `liberiaEmrCancelledPayments` makes a second run throw.
- The directory gets the suffix `-liberia1`, so browsers do not use a cached chunk.
- `node --test distribution/frontend/patch-billing-cancelled-payments.test.cjs`. Set `BILLING_DIST` to the npm package's `dist` to run it against the real bundle.
