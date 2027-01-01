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
| Correct a payment | The Facility in-charge cancels it with a reason, then it is entered again. See [Cancelling a payment](#cancelling-a-payment) |
| Print a receipt | Works, once something has been paid. It lacks the client identifier |
| Reconcile at end of day | Works, on paper: the takings of the day are shown and printed, and the count is written on the print. See [End of day](#end-of-day) |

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

**Home > End of day takings** shows what was taken on a day, to compare with the cash counted. The pinned module
has no usable report of its own: it keeps settings for one but ships none, its timesheets have no screen, and the
cards on the billing page add up all bills, not the day's.

### Steps for the cashier

1. Finish the last payment of the day. Open **Home > End of day takings**. It opens on today and shows only the
   payments that you recorded.
2. Count the cash. Compare it with the **Cash** line under *By payment mode*. Leave out the change float.
3. Compare **Mobile Money** with the messages or statement of the operator.
4. If they differ, go through *List of payments* with your receipts. Look at *Voided payments* and *Refunds* too:
   they are not in the total.
5. Press **Print**. Write the cash counted and the difference, sign, and give it to the supervisor. **Download CSV**
   gives the same rows for a spreadsheet.

If the page says that the takings could not be loaded, it does not mean that nothing was taken. Press **Refresh**.

### Steps for the supervisor

1. Open **Home > End of day takings**. It shows every cashier at the facility.
2. Choose each cashier in turn, and compare with the print and the cash that they hand over. Sign the print.
3. Choose **All cashiers** and print it for the facility's record.
4. For an earlier day, change the date. If a figure is now lower than on the signed print, a payment was voided
   later: it is listed under *Voided payments* with the date.

### Cancelling a payment

A saved payment is never deleted or changed. When one is wrong, for example a wrong amount, a wrong mode or a payment
entered twice, the Facility in-charge cancels it:

1. Open **Home > End of day takings** and choose the day on which the payment was recorded.
2. Find it in *List of payments*, by receipt number and time. Press **Cancel payment**.
3. Write the reason, without the client's name. Press **Cancel payment** again. This cannot be undone.
4. The payment leaves the total. It stays under *Voided payments*, with the time, who cancelled it and the reason, on
   the day it was recorded and on the day it was cancelled. The cashier sees it too.
5. The bill waits for payment again. The cashier opens it and enters the right payment.

The cashier cannot cancel a payment, and neither can the Systems Administrator. The server decides this: see
[module-access-enforcement.md](../security/module-access-enforcement.md#saved-payments).

### Who sees what

A cashier (Finance) sees their own takings. The Facility in-charge sees every cashier's, through a privilege of its
own, `View All Cashier Takings`. The Systems Administrator can take payments, so sees their own. No other role sees
any. The server decides this, also for the file: see
[module-access-enforcement.md](../security/module-access-enforcement.md#end-of-day-takings).

### What is counted

| Case | Rule |
| --- | --- |
| Amount | `amount_tendered`. The app sends the whole bill total as `amount`, and does not accept more than is due, so no change is included |
| Cashier | The user who recorded the payment (`creator`), which the server writes. Not the bill's cashier, who made the bill, and not the payment's provider, which is optional. A user without a provider record is shown too |
| Day | Midnight to midnight on the server's clock (Africa/Monrovia), whatever the browser's clock says |
| Part payments, two modes on one bill | Each payment is a row, with the same receipt number |
| Voided payment, or payment on a voided bill | Not counted. Listed on the day it was recorded and on the day it was voided. Shown with who voided it and the reason as it was entered |
| Refund | Listed on the day it was completed, under the user who completed it. Not taken off, because the module does not record how it was paid out |
| Adjusted bill | Its payments are counted as recorded, and marked. If a payment was entered again on the new bill, both rows are shown |
| Retired cash point or payment mode | Counted |
| Reference | Shown when the payment holds one. The app does not save it today |
| Cash point | The bill's. The module does not record where a payment was taken |
| Central | Bills are not sent to central, so the page is hidden there |

Figures come from the billing tables at the moment of asking, not from the nightly reporting data. No client is
named. Nothing is stored: neither the count nor that a day was closed.

## Access

The Finance role holds `View Cashier Bills`, `Manage Cashier Bills` and `View Cashier Metadata`. That
covers billing, finalising, payment, receipts and their own end of day takings. The Facility in-charge also holds
`View All Cashier Takings` and `Cancel Cashier Payments`. No production role holds the following, so only a
super user can do them. None is granted here; each needs a line in the approved matrix.

| To | Privilege |
| --- | --- |
| Delete a bill made by mistake | `Delete Cashier Bills`. If it has payments, also `Cancel Cashier Payments` |
| Ask for, and approve, a waiver or discount (Q14) | `Manage`, `Approve` and `View Bill Discounts` |
| Refund | `Request`, `Approve`, `Complete` and `View Bill Refunds` |
| Open and close a shift | `View` and `Manage Cashier Timesheets` |

## Known limits

- The PDF receipt still lists a cancelled payment in its payment rows. Its *amount due* is right.
- The bill page does not show cancelled payments. They are on the *End of day takings* page.
- The bill page shows *Delete bill* on a pending bill to everyone. It works only with `Delete Cashier Bills`.
- Cancelling a payment does not record how the cash was handed back. Write it in the reason.

## Open items

- A bill whose payment was cancelled stays as unpaid. Who may delete it, if it was made by mistake.

- The fee schedule, per facility or national, and who approves changes to it.
- Registration at LRD 200, and LRD as the only currency: confirm or withdraw.
- Medicines: whether a charge applies to each, and the price.
- Exemptions and waivers (Q14), unpaid bills at discharge (Q15), receipt content (Q25).
- The mobile money reference number, needed to match payments with the operator's statement.
- End of day: whether to store the count and close the day (a possible next step), and who signs with the cashier.
- How a refund is paid out should be recorded before refunds are switched on, so that it can be taken off the cash.
- Insurance schemes and claims (EMR.J.FXNREQ.N1 to N3) are not covered.
