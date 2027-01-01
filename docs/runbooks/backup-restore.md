# Runbook — backup and restore

Encrypted backups are contractual (MOH ICT SOPs). Audit-log retention of ≥ 3 months depends
on this schedule, not only on the audit module's own settings.

> ⚠ **Status: not yet implemented.** Backup encryption is an open item in
> [../security/moh-ict-sop-mapping.md](../security/moh-ict-sop-mapping.md) (D3) and blocks
> go-live sign-off. This runbook is the specification to build against.

## What must be backed up

| Item | Contains | Frequency |
| --- | --- | --- |
| MariaDB database | all patient data; at central also the `openmrs_mgmt` sync schema and the `openmrs_identity` schema (CPIs and links, which nothing else holds). Every instance also holds `liberiaemr_etl`, the reporting ETL schema: a **full flattened copy of the clinical record**, so a dump that includes it needs the same encryption. It can be rebuilt from `openmrs`, so a backup may leave it out ([reporting-etl.md](reporting-etl.md)) | daily, plus before every upgrade |
| `openmrs-data` volume | attachments, uploaded files | daily |
| `sync-queue` volume | undelivered sync messages | daily |
| `facility.env` | connection secrets | on change — **store in the MOH secret store, never in git**. Keep it apart from the database backup: it also holds the key for the codes of authenticator apps ([second-step.md](second-step.md)) |

Configuration is **not** backed up: it is reproducible from the release tag. That is the
point of the two-artefact model.

## Requirements

- **Encrypted at rest.** An unencrypted database dump on a facility shelf is a PHI breach.
- **Off-site copy**, given the disaster-recovery scenario is total facility loss.
- **Retention ≥ 3 months**, to satisfy the audit-log retention control.
- **Restore rehearsed quarterly.** An untested backup is an assumption.

## Restore

1. Stop the stack, from `distribution/compose/facility`:
   `docker compose --env-file ../../env/facility.env down`
2. Restore the database volume from the encrypted backup.
3. Restore `openmrs-data` and `sync-queue`.
   **Turn appointment reminders off before the backend starts.** The restored database does not know the
   messages sent since the backup, the clients who said No since then, or the appointments that were cancelled.
   Start only the database, and run this also when you think that reminders are off:

   ```bash
   docker compose --env-file ../../env/facility.env up -d --wait db
   docker compose --env-file ../../env/facility.env exec db sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" openmrs \
     -e "UPDATE global_property SET property_value = '\''false'\'' WHERE property = '\''liberiaemr.reminders.enabled'\''; SELECT property, property_value FROM global_property WHERE property = '\''liberiaemr.reminders.enabled'\''"'
   ```

   `--wait` returns when the database is ready. If it reports that `db` is unhealthy, or the second command cannot
   connect, repeat both commands: a large database can need longer than the health check allows.

   The answer must be `false`, or empty on a release that has no reminders. On a **copy** that is restored for a
   test or a rehearsal, also empty `LIBERIAEMR_SMS_ALLOWED_HOSTS` in its env file, and never turn reminders on.
4. Start with `LIBERIAEMR_VERSION` set to **the release the backup was taken from** — not
   the latest. Restoring an old database under a newer release runs migrations against data
   that has not been through the upgrade test.
5. If the backup predates the binlog-password rotation in
   [binlog-credentials.md](binlog-credentials.md), run that runbook on the restored database
   before step 6: the backup brings the old, leaked passwords back into force.
6. Verify: login, patient search, a chart, MCH enrolments, sync queue draining.
   Then force one full run of the reporting ETL, whether or not the backup held
   `liberiaemr_etl`: an incremental run never removes rows that the restored database no
   longer holds ([reporting-etl.md](reporting-etl.md), "Forcing a full rebuild").
7. If the facility sends appointment reminders, turn them on again **the next day**, before 09:00
   ([sms-gateway.md](sms-gateway.md), section 9). On the day of the restore, clients could get a message a second
   time. First ask staff to enter again the answers about SMS, the cancelled appointments and the deaths that were
   recorded after the backup.
8. Record the restore in the operations log.

## To build

- [ ] Backup script with encryption
- [ ] Scheduled execution and off-site copy
- [ ] Restore verification job
- [ ] Quarterly rehearsal added to the operations calendar
