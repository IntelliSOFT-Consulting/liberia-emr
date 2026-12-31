# Stock metadata specification

What a facility needs to receive and count stock, to be warned about expiry and low stock, and to
report on both (LE-33; DAK process EMR.I). The EMR's stock stands alone: mSupply is deferred
([integration/msupply](../../integration/msupply/README.md)).

Read from the pinned source: stockmanagement 3.0.0, `esm-stock-management-app` 3.2.1, Initializer
2.12.0, core 2.8.8, webservices.rest 3.5.0. **Not yet run on a server.** Use
[Showing an alert](#showing-an-alert).

## What stock reads

Initializer 2.12.0 has **no stock domain**. It loads what stock shares with the rest of OpenMRS;
everything else comes with the module or is made in the application.

| Item | Comes from | Production | `content-demo` |
| --- | --- | --- | --- |
| Tags *Main Store*, *Main Pharmacy*, *Dispensary* | The module. Content must not declare them | Module | Same |
| Stock locations | `locations/` in the site package | The pharmacy (LE-33) | None of its own |
| Operation types: receipt, opening stock, stock take, adjustment, disposal, requisition, issue, return, transfer out | The module | Module | Same |
| Item category, packing unit, source type, adjustment and stock take reasons | `ocl/`, CIEL stock export | Loaded; they are the app's default lists | Same |
| Roles and privileges | `roles/`, `privileges/` | Seven inventory roles | Same |
| Alert jobs | The module, corrected by `liquibase/` | On (LE-33) | Same |
| Settings | `globalproperties/` | Email off (LE-33); the rest are defaults | None |
| Menu | Frontend config | App menu (LE-33) | None |
| Parties | Made by the module, one per location and per source | | |
| Sources (suppliers), items, pack sizes, stock rules, user role scopes | **Application only.** Items can also be imported | None | None |

`billing` can price a stock item from content, but only one that already exists.

### Lists

Used as CIEL publishes them; nothing local is added.

| List | Answers |
| --- | --- |
| Category | Medication, Non-drug |
| Source type | Donation, Commercial/sales, Other, Unknown |
| Adjustment and stock take reason | Medication expired, Medication spillage, Miscellaneous |
| Packing unit | Ampule, Blister tablet, Bottle, Box, Can, Capsule, Container, Dose pack, Gel, Piece, Strip, Tablet, Vial |

The module's own settings for these lists (`stockmanagement.*ConceptId`) name concepts we do not
load. Only its old built-in page reads them, so they are left alone.

## Locations

The tag on a location decides what can happen there.

| Tag | Operations |
| --- | --- |
| Main Store | Receipt, issue, transfer out, and the destination of requisitions and returns |
| Main Pharmacy, Dispensary | Requisition and return, and the destination of issues |
| Any of the three | Opening stock, stock take, adjustment, disposal, stock rules, user scopes |

Neither facility's store is known, so each site's **pharmacy carries both Main Store and Main
Pharmacy**. Goods are received straight into it. Requisition, issue and return need a second place
and are not useful until there is one.

When a store is confirmed: add its row to the site's `locations-<site>.csv` with a new UUID
variable, set its *Main Store* tag, and clear that tag on the pharmacy. Send stock already
held to the store with a *Return* from the pharmacy.

The module adds a *Main Store* and a *Main Pharmacy* of its own to every database.
`stock-management.xml` retires each one, unless stock, a rule or a user scope already uses it. If one
stays, the facility used it: issue its stock to the pharmacy before retiring it by hand.

## Alerts

| | Expiry | Low stock |
| --- | --- | --- |
| Job | *Stock Batch Expiry Job* | *Stock Rules Evaluation Job* |
| Fires when | A batch with stock left expires within the item's *expiry notice*, or 120 days if it has none | Stock is at or below the quantity of a *stock rule* |
| Told | Users scoped to that location as Inventory Manager, Clerk or Administrator; also those scoped to the main store who have none of it at their own | Users scoped to that location in the rule's *alert role* |
| Repeats | Never. One alert per batch | After the rule's *notification frequency* |

**Two things had to be corrected.** The module installs both jobs switched off, so nothing ever
fired. They now start with the server and run hourly. Daily at midnight, the module's timing, never
happens where the server is off at night. Running hourly does not repeat an alert.

**Where an alert is seen**

- **Stock home page, *Inventory alerts*:** batches expiring within 180 days. The app works this out
  itself and needs no job. The 180 days are fixed.
- **OpenMRS alerts:** both jobs write here, for 7 days. **No pinned O3 app shows them.** They can be
  read at `/ws/rest/v1/alert`, where a user reads their own alerts and a user with *Manage Alerts* reads
  all of them. So a low-stock alert fires but staff do not see it; until a screen is
  built, use the Stock-Out Report.
- **Email: off.** OpenMRS sets `mail.smtp_host` to `localhost`, which the module takes as working
  email, and the expiry job then writes to every recipient with an address. Content sets it empty.
  Leave *Mail role* blank on rules, and `stockmanagement.stockOperationNotificationEmail` unset.
  Password reset has its own mail settings and is not affected.

### Where a facility sets its levels

None is set here.

| Level | Where | Used by |
| --- | --- | --- |
| Expiry notice, in days | Item, *Stock item details* | Expiry alert and the *Expiring stock* count |
| Reorder level | Item, *Stock item details* | Stock-Out Report. **It does not raise an alert** |
| Rule quantity, per location | Item, *Rules* | Low-stock alert |

### Showing an alert

On a training or UAT server. **All values below are test values, not advice.** A super user cannot
give themselves a scope, so two accounts are needed.

1. As a super user, give a test user the role *Inventory Manager*. In *Stock Management > User role
   scopes*, scope that user and role to the pharmacy, enabled, permanent, with every operation.
2. As the test user, open *Stock Management* from the app menu. In *Items*, add a medicine that
   expires, with an expiry notice of 90 days, a dispensing unit and one packaging unit.
3. In *Operations*, start *Opening Stock* at the pharmacy: a new batch number, an expiry date 60 days
   away, quantity 5. Submit and complete it.
4. **Expiry on screen:** the stock home page lists the batch under *Inventory alerts*.
5. In the item's *Rules*, add a rule for the pharmacy: quantity 10, alert role *Inventory
   Manager*, mail role blank, both frequencies 60 minutes.
6. Wait for the hourly run, or run both jobs now and check the result:

   ```bash
   STOCK_PASSWORD=... qa/api/stock/fire-stock-alerts.py --base-url https://<server> \
     --allow-host <server> --user <super user> --expect-expiry <batch no> --expect-low "<item name>"
   ```

   Expect *Batch … expires on …* and *Stock alert: … at or below threshold …*, and no email.
7. Run it again: no second expiry alert. To repeat the test, use a new batch number.
8. In *Reports*, run the Stock-Out Report, the Stock Expiry Report and the Stock Consumption Report.
   This needs the role *Inventory Reporting*, scoped as in step 1.

## Reports

Fourteen come with the module, as CSV files made in the background.

| Needed | Report | Note |
| --- | --- | --- |
| Receipts | Stock Receipt Report | |
| Expiry | Stock Expiry Report, Stock Expiry Forecast Report | |
| Low stock | Stock-Out Report | Set the reorder level ratio to 100 for items at or below their reorder level. Left empty, it lists only items at zero |
| Consumption | Stock Consumption Report | Counts every movement out. **Medicines dispensed to clients are missing while dispensing does not deduct stock**: they appear only as a stock take difference |

## Items and opening balances

- **Items** can be imported in the application (*Items > Import*, CSV, 2 MB), by a user with
  `Task: stockmanagement.stockItems.mutate`. Fill a copy of the header-only
  [template](templates/stock/stock-items-SITE.csv), then run
  `scripts/validate/stock-content.sh --items <file>`. The import reads columns by position.
- **IDs are that server's own numbers**, not UUIDs, so a file made for one facility is wrong at the
  other. List them there:

  ```sql
  SELECT drug_id, name, strength FROM drug WHERE retired = 0 ORDER BY name;
  SELECT c.concept_id, n.name FROM concept c JOIN concept_name n ON n.concept_id = c.concept_id
   WHERE c.uuid = '<uuid>' AND n.locale = 'en' AND n.concept_name_type = 'FULLY_SPECIFIED';
  ```
- **Purchase price stays empty** until medicine prices are approved. Billing charges it when there is
  no selling price, and the check refuses it without `--prices-approved`.
- **Any stock item starts billing for that medicine**: from then on each prescription of it makes a
  bill line, at 0 if there is no price (Q82). Agree this before loading items.
- **Opening balances cannot be imported.** Count the shelves, then enter batch, expiry and quantity
  as an *Opening Stock* operation.

## Access

Stock needs a privilege **and** a scope: a user with an inventory role but no scope sees nothing.

| Role | Can |
| --- | --- |
| Inventory Clerk | Create operations, receive, keep sources |
| Inventory Manager | The same, and approve, and keep items and rules |
| Inventory Administrator | The same, and give scopes |
| Inventory Reporting | Run reports |
| Inventory Provider Access, Inventory Dispensing | See quantities; dispense from stock |

**None of these has a row in the approved matrix, and no facility role holds a stock privilege**,
the Pharmacist included. Until rows are approved, only a super user can open stock. Missing:

| Job (DAK) | Needs |
| --- | --- |
| Storekeeper: receive, count, issue | Inventory Clerk. No such login role exists |
| Whoever approves operations and sets rules | Inventory Manager |
| Pharmacist or dispenser: see and dispense stock | Inventory Dispensing |
| Officer in charge: reports | Inventory Reporting. It also brings `Manage Scheduler` and `Get Patients` |
| Whoever gives scopes | Inventory Administrator |

## Before dispensing deducts stock

LE-31's pharmacy specification lists six conditions. **Deduction stays off**
(`enableStockDispense`). None is fully met.

| Condition | State |
| --- | --- |
| 1. Every dispensed medicine has a stock item and a batch | Open. Needs the item list and opening count |
| 2. The pharmacist has the privilege and a scope | Part met: the pharmacy can now hold stock and be scoped. The role is not approved |
| 3. After a substitution, the right medicine's batches | Open. In the dispensing app |
| 4. A prescription without a duration | Open. A `validateBatch` setting to decide with the pharmacy |
| 5. Quantity in the batch's packaging unit | Open. In the dispensing app |
| 6. A failed deduction leaves stock unchanged | Open. In the dispensing app |

## What the pinned versions do not do

- Show OpenMRS alerts, or low stock, on any screen.
- Alert on more than four items per user per run. The rest of the expiring batches follow an hour
  later. **Low-stock rules beyond the fourth are skipped until their notification frequency passes,
  and then the same four come first.** Rely on the Stock-Out Report.
- Alert on a batch that has already expired.
- Count stock-outs on the home page: *Out of stock* shows the number of **all** stock items.
- Leave used-up batches out of *Inventory alerts*, or show their quantity. It reads one page of
  batches and items, so a long list is cut.
- Print a facility logo on stock and bin cards.
- Propose a requisition from the reorder level (DT.LAB.7).
- Send stock to central.

## Checks

- `scripts/validate/stock-content.sh [--ocl <exports>]`: locations, jobs, email, roles, menu, lists.
- `scripts/validate/stock-content.sh --items <file>`: a filled item file.
- `scripts/validate/tests/stock-content.test.sh`

## Questions

- Does each facility have a medical store apart from the pharmacy? What is it called? Does any ward
  or clinic hold its own stock?
- Who receives, approves and counts stock, and may one person create and approve the same
  operation? Which login roles get the inventory roles?
- Which items does each facility stock, in what packs, and when will the opening count be done?
- How many days before expiry should staff be warned, and is it the same for every item?
- What are the reorder level and the alert quantity of each item, and who changes them?
- Who supplies each facility?
- Are three reasons for an adjustment enough? There is none for theft, damage or a counting error.
- Where should staff see a low-stock alert: the home page, the stock page, or both?
