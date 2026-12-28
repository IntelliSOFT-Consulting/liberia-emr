# Billing metadata specification

What the cashier needs to bill, take payment, print a receipt and close the day (LE-34; DAK process
EMR.J). Read from the pinned source: billing 2.3.0, `esm-billing-app` 1.3.1, stockmanagement 3.0.0,
Initializer 2.12.0. Not yet run end to end on a server.

> **No fee schedule has been supplied.** The only price loaded is registration, LRD 200, taken from
> the DAK user scenarios. It and the currency still need confirming ([Open items](#open-items)).

## Against the cashier scenario

| Step (EMR.J) | State |
| --- | --- |
| Bill from services rendered | Works for any service in the fee schedule. Today that is registration |
| Take payment, cash or mobile money, in full or in part | Works. The reference number typed for a payment is **not saved** by the app |
| Balance on a part payment | Works. The bill stays `POSTED` and the receipt shows the amount due |
| Print a receipt | Works, once something has been paid. It lacks the client identifier |
| Reconcile at end of day | **Not available.** See [End of day](#end-of-day) |

## What billing reads

| Item | Loaded by | Production content | Demo only |
| --- | --- | --- | --- |
| Payment modes | `paymentmodes/` | Cash, Mobile Money (national) | Bank transfer, Paypal |
| Cash points | `cashpoints/` | One per facility, at its OPD (site package) | Three demo points |
| Service types | No domain of their own. They are concepts: `ocl/`, `concepts/` | The CIEL *Billable Services Set*, the app's default list; *Registration Services*, local, used by the registration service and not in that list | |
| Billable services | `billableservices/` | Registration (national) | Four demo services |
| Prices | `cashieritemprices/` | Registration (national) | |
| Exemption rules, timesheets | No domain. REST only | None | |
| Receipt number, logo, currency | `globalproperties/` | Sequential number, MOH seal, `LRD` | |
| Menu | Frontend config | Home page *Billing*, for `Manage Cashier Bills` | |

Load order is locations, concepts, services, payment modes, cash points, prices, whatever the
package.

### Decisions

- **A new site names its own variable**, as Barnersville does (`var.billing.cashPoint.<site>.uuid`).
  Careysburg keeps the shared name because release 1.0.0 shipped it.
- **One cash point per facility.** A bill made from an order goes to the first cash point the module
  finds, so a second one would receive bills at random.
- **Mobile Money has no attributes.** The app neither shows nor sends them.
- **The bill's cashier is the signed-in user.** Content used to name the admin provider, which put
  that name on every receipt. With no `postBilledItems.cashier`, the server uses the user's own
  provider record. **Every cashier account needs one**; taking a payment already needed it.
- **The app's non-paying groups are switched off** (`nonPayingPatientCategories`). It offered *child
  under 5* and *student*, which nobody approved, and choosing one stopped the visit from starting.
  *Non paying* itself still works.
- **A bill line uses a listed price** (LE-654): one of the current prices of its service or stock item,
  and a quantity of at least 1. A saved line keeps its price when the list changes. To charge a
  different amount, use the price list, a discount or an exemption.
- **`billing.timesheetRequired` stays unset.** The app has no screen to open a timesheet.

## Adding a fee schedule

Prices come only from a schedule the facility or the MOH has approved. Record who approved it, and
when, in the pull request.

1. Copy the two header-only [templates](templates/fee-schedule/) into the facility's package,
   `content-packages/content-site-<site>/configuration/backend_configuration/`:
   `billableservices/billableservices-<site>.csv` and
   `cashieritemprices/cashieritemprices-<site>.csv`. A schedule for every facility goes in
   `content-liberia-national` instead, in the files already there.
2. Declare a UUID for each row in that package's `variables.properties`.
3. Fill one row per service and one price per service, against Cash. The cashier picks the real
   payment mode when the money is taken. A second price is only for a different amount by mode.
4. Run `scripts/validate/billing-content.sh`.

| Column | Value |
| --- | --- |
| Concept | `${var.concept.*}`. For a laboratory test, the concept that is ordered: this is what bills the order |
| Service Type | `${var.concept.*}`, normally a member of the *Billable Services Set*. A name that matches nothing is dropped silently |
| Price | Digits, at most two decimals, no currency |
| Payment Mode, Billable Service | `${var.paymentmode.*}`, `${var.billableservice.*}` |

- **A free service has no row.** Do not price it at 0: a bill of 0 can never be paid or closed.
- To withdraw a service, set `Void/Retire` to `TRUE` on it and on its price. Do not delete the rows.
- A changed price applies to new bills. Existing bills keep the price they were made with.
- **Medicine prices cannot be loaded from content.** They hang on a stock item, which is created in
  the application.

The check cannot tell whether a price is approved.

## Bills made from orders

The module listens for new orders. This happens in the background, after the order is saved, and a
failure there is only logged, so it cannot stop an order.

| Order | Result |
| --- | --- |
| Laboratory test with an enabled billable service | One line at its price |
| Laboratory test without one | No bill. This is every test today |
| Medicine with a stock item | One line at the stock item's selling price; else its **purchase price**; else 0 |
| Medicine with no stock item | No bill |

**The purchase price is a cost, not an approved fee.** Until medicine prices are approved, leave
*purchase price* blank on stock items. The line is then 0 but the bill stays pending, so the chart
shows *UNPAID*. Neither case can be switched off by configuration.

## Care is never blocked

The pinned order, laboratory, dispensing, queue, ward and patient chart apps never read a bill, so none
of their steps waits for payment. What staff see is the *PAID* / *UNPAID*
tag in the chart, which is information only. If a bill cannot be created at check-in, the visit still
starts. Emergency, GBV and free services need no cashier step. Whether an unpaid bill may delay
discharge is Q15; nothing here delays it.

## Receipt

The PDF shows the seal, date, receipt number, client name, gender, date of birth, items, total,
payments by mode, amount due and cashier. The DAK proposal also asks for the client identifier, which
the module does not print and has no setting for. The date is the bill's, not the payment's. Q25
decides what must be shown.

## End of day

The pinned module has no usable reconciliation report:

- It keeps settings for shift and daily reports (`billing.reports.*`, `billing.defaultShiftReportId`)
  but ships no report and no code that runs one.
- It has timesheets (clock in and out per cashier and cash point), but only over REST. The app has no
  screen for them, and no production role holds the timesheet privileges.
- The cards on the billing page add up **all** bills, not the day's, and leave out part-paid bills
  from both *pending* and *paid*.

**Smallest option, not built:** one daily takings report in the existing `liberiaemrreports` module,
by cashier, cash point and payment mode, to compare with the cash counted. It needs a decision on who
may run it, because that module's privilege is for national reports. The figures are all in the
module's tables:

```sql
SELECT cp.name AS cash_point, p.provider_id AS cashier, pm.name AS payment_mode,
       COUNT(*) AS payments, SUM(p.amount_tendered) AS taken
FROM cashier_bill_payment p
JOIN cashier_bill b ON b.bill_id = p.bill_id AND b.voided = 0
JOIN cashier_cash_point cp ON cp.cash_point_id = b.cash_point_id
JOIN cashier_payment_mode pm ON pm.payment_mode_id = p.payment_mode_id
WHERE p.voided = 0 AND p.date_created >= :day AND p.date_created < :day + INTERVAL 1 DAY
GROUP BY cp.name, p.provider_id, pm.name;
```

Use `amount_tendered`: the app sends the whole bill total as `amount`. Refunds are separate records
and must be taken off once refunds are in use.

## Access

The Finance role holds `View Cashier Bills`, `Manage Cashier Bills` and `View Cashier Metadata`. That
covers billing, finalising, payment and receipts. No production role holds the following, so only a
super user can do them. None is granted here; each needs a line in the approved matrix.

| To | Privilege |
| --- | --- |
| Delete a bill made by mistake | `Delete Cashier Bills` |
| Ask for, and approve, a waiver or discount (Q14) | `Manage`, `Approve` and `View Bill Discounts` |
| Refund | `Request`, `Approve`, `Complete` and `View Bill Refunds` |
| Open and close a shift | `View` and `Manage Cashier Timesheets` |

## Open items

- The fee schedule, per facility or national, and who approves changes to it.
- Registration at LRD 200, and LRD as the only currency: confirm or withdraw.
- Medicines: whether a charge applies to each, and the price.
- Exemptions and waivers (Q14), unpaid bills at discharge (Q15), receipt content (Q25).
- The mobile money reference number, needed to match payments with the operator's statement.
- Who runs and signs the daily reconciliation.
- Insurance schemes and claims (EMR.J.FXNREQ.N1 to N3) are not covered.
