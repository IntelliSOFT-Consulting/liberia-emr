# Runbook — go-live checklist

First go-live scope: **maternal health** — ANC, Labour & Delivery, PNC, Family Planning —
at Careysburg and Barnersville Health Centers.

## Blocking items

Go-live cannot proceed while any of these is open.

### Security — see [../security/moh-ict-sop-mapping.md](../security/moh-ict-sop-mapping.md)
- [ ] A4/A5 — password expiry and history checked on a running server, and the accounts of services named in `liberiaemr.password.serviceAccounts` ([deploy.md](deploy.md#password-age))
- [ ] A7 — re-pin the login app and runtime-verify the 10-minute human-idle logout and the servlet session timeout
- [ ] B4 — named-account policy in training and operations
- [ ] C3 — log review confirms no PHI in application logs
- [ ] D3 — backup encryption implemented and a restore rehearsed

### Metadata — see [../metadata-specs/mch.md](../metadata-specs/mch.md)
- [ ] CIEL mappings for the partograph concepts
- [ ] Coded answers for amniotic fluid and moulding declared or mapped
- [ ] Programme outcome concepts agreed
- [ ] Lost-to-follow-up interval defined
- [ ] ANC Number format confirmed by the MOH
- [ ] The five MCH forms written and reviewed
- [ ] Indicator definitions agreed

### Distribution
- [ ] Every version in `distro.properties` reconciled against RefApp 3.7.1 (ADR 0006)
- [ ] The three VERIFY items in `distro.properties` closed — `omod.spa` off SNAPSHOT,
      `omod.dispensing` confirmed or dropped, `omod.htmlformentry` confirmed or dropped
- [ ] Clean install on an empty database passes
- [ ] **Upgrade from the previous release passes** — see `qa/upgrade/`
- [ ] Images published and immutable

### Clinical
- [ ] e-partograph implemented, alert/action geometry confirmed against the DAK
- [ ] Offline behaviour tested by actually disconnecting the facility, not by mocking it
- [ ] UAT signed off (`qa/uat/`)

### Sync
- [ ] Identity reconciliation policy agreed (ADR 0005)
- [ ] Facility→central push tested including a multi-day outage and recovery
- [ ] Mutual TLS working with MOH ICT Unit certificates
- [ ] Sync conflicts page reads the queue at central: on a database created before it, run the
      grant in `distribution/compose/central/initdb/10-sync-mgmt-db.sh` by hand once
- [ ] `Sync Conflict Reviewer` given only to the named reviewers the MOH agrees
- [ ] Broker enrolment rendered with this release, so every facility has its
      `recon.facility.<code>` queue, and each facility enrolled with `schema_only` has
      `SYNC_RECON_SINCE` set to its enrolment date (sync-operations.md section 15)
- [ ] Identity schema present at central: on a database created before it, run
      `distribution/compose/central/initdb/20-identity-db.sh` by hand once and restart OpenMRS so
      the module creates its tables; the identity task then assigns every existing patient a CPI at
      `liberiaemr.identity.batchSize` a run (about 3.5 days for a million at the defaults of 200 a minute,
      so raise it for the backfill)

### Operations
- [ ] The module check reports `OK` on every server, and an administrator has received a test alert
      from each ([module-check.md](module-check.md))
- [ ] Backup running, off-site, and a restore rehearsed
- [ ] Disaster recovery rehearsed
- [ ] MOH ICT Unit trained on all four runbooks
- [ ] Facility staff trained on the demo stack — **never on production**

## Cutover

1. Freeze configuration changes.
2. Final backup of any pre-existing system.
3. Deploy the release per [deploy.md](deploy.md).
4. Verify the post-deploy checks at both facilities.
5. Register a test patient, complete an ANC encounter, confirm it reaches central.
6. **Void the test patient.** Do not leave test data in a production database.
7. Release to clinical use with support on site.

## After go-live

Production content is **append-only** (IMPLEMENTATION.md §9). No UUID changes, no concept
type changes, no deletion of program states patient data references. Corrections are made
by retiring and replacing, with a migration — never by editing in place.
