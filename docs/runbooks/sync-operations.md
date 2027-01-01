# Runbook: sync operations

Operating the facility to central push day to day: enrolling and removing facilities,
rotating certificates and keys, and handling what the alerts raise. The design is
[sync-eip.md](../architecture/sync-eip.md); the broker and images are described in
[distribution/broker/README.md](../../distribution/broker/README.md) and
[distribution/sync/README.md](../../distribution/sync/README.md).

**Rehearsal status:** sections 7 to 9, 11 and 13 to 17 are exercised by the `qa/sync/` checks
named in them. Sections 1 and 6 run on the dev pair with throwaway material (section 18).
Sections 1 to 6 have not yet been rehearsed end to end with MOH-issued material, and section
19 not at all; do both before go-live.

Commands assume the repository is checked out on the host and the stacks run with Docker
Compose. At central, `central` below stands for
`docker compose -f distribution/compose/central/docker-compose.yml --env-file distribution/env/central.env`;
at a facility, `facility` stands for
`docker compose -f distribution/compose/facility/docker-compose.yml --env-file <facility env> --profile sync`.
After changing an env file, apply it with `up -d <service>`; `restart` keeps the old values.

## Where things are

| What | Where |
| --- | --- |
| Broker enrolment and server certificate | `BROKER_CERTS_DIR` at central, readable by uid 1001; `public/` also by uid 10001 |
| Receiver certificate and PGP keys | `RECEIVER_CERTS_DIR` at central, readable by uid 999 |
| Facility certificate and PGP key | `SYNC_CERTS_DIR` at the facility, readable by uid 999 |
| Operator (admin) certificate | Kept off the servers; brought to central only for an admin session |
| CA, revocation list, PGP key custody | MOH ICT Unit |

Operator tools, run at central:

- `scripts/sync/broker-admin.sh --admin <admin dir> <artemis command>` runs the Artemis CLI
  with the admin certificate on the broker's loopback acceptor.
- `scripts/sync/conflicts.sh` lists and resolves conflicts by hand; the Sync conflicts page
  (section 8) is the usual way.

Useful checks: `broker-admin.sh ... queue stat --queueName DB-SYNC-REC.DB-SYNC-RECEIVER`
(messages waiting for the receiver) and `... --queueName DLQ`.

## 1. Enrol a facility

A facility code is lowercase letters, digits and hyphens (`careysburg`). It names the
certificate, the PGP key and the broker address, and must be the facility's `FACILITY_CODE`.

1. **Certificate.** The MOH ICT Unit issues a client certificate with subject
   `C=LR, O=MOH LiberiaEMR, CN=<code>` and extended key usage `clientAuth`, as a PKCS#12
   file with its password, plus a truststore holding the CA.
2. **PGP key.** On an offline machine, with a passphrase from the password manager:

   ```bash
   export GNUPGHOME="$(mktemp -d)"
   gpg --batch --pinentry-mode loopback --passphrase "$PASS" --quick-gen-key '<code@sync.liberiaemr>' rsa3072 sign never
   FPR="$(gpg --batch --with-colons --list-keys '<code@sync.liberiaemr>' | awk -F: '/^fpr/ {print $10; exit}')"
   gpg --batch --pinentry-mode loopback --passphrase "$PASS" --quick-add-key "$FPR" rsa3072 encr never
   gpg --batch --armor --export '<code@sync.liberiaemr>' > <code>-pub.asc
   gpg --batch --pinentry-mode loopback --passphrase "$PASS" --armor --export-secret-keys '<code@sync.liberiaemr>' > <code>-sec.asc
   ```

   The user id must be exactly `<code@sync.liberiaemr>`, the id the facility's sender signs
   with; the receiver only reads a message signed by the key its header names.
3. **Facility material.** Build `SYNC_CERTS_DIR` for the facility:

   ```
   client.p12  client.pass  truststore.p12  truststore.pass  pgp.pass
   pgp/<code>-sec.asc  pgp/sync-receiver-pub.asc
   ```

   Give it to uid 999, mode 600 for files and 700 for directories, and install it at the
   facility by a person or over a trusted remote session. `<code>-sec.asc` never leaves the
   facility after that.
4. **Central.** Copy `<code>-pub.asc` into `RECEIVER_CERTS_DIR/pgp/`. Re-render the broker
   enrolment with the full facility list, then restart the broker and the receiver (it reads
   PGP keys only at start):

   ```bash
   scripts/security/render-broker-config.sh --out "$BROKER_CERTS_DIR" --ca ca.pem \
     --broker-cert broker.pem --receiver sync-receiver.pem --admin broker-admin.pem \
     --facility careysburg=careysburg.pem --facility <code>=<code>.pem
   central restart artemis && central restart sync-receiver
   ```
5. **Facility.** Set `FACILITY_CODE`, `ARTEMIS_URL`, `SYNC_CERTS_DIR` and the sync account
   (section 6) in the facility env, then `facility up -d`. For `ARTEMIS_URL`, prefer HTTPS,
   which needs nothing from the facility's network but HTTPS to central:
   `ARTEMIS_URL=ssl://artemis:61617` with `SYNC_CENTRAL_URL=https://<central host>`, and
   `SYNC_HTTP_PROXY` if the network forces a proxy (distribution/broker/README.md, "Reaching it
   over HTTPS"). Directly, where 61617 is open: `ssl://<central host>:61617`.

   On its first start the sender sends every record already in the facility database, then
   carries on with new changes (`SYNC_SNAPSHOT_MODE=initial`). The clinic can keep working
   while it runs, but changes made meanwhile wait behind the load. It sent a few records a
   second on the test stacks, so a database of hundreds of thousands of records takes hours
   to days; time it on a copy of the facility's data first. Before that start:
   - Enrol one facility at a time. The load reads the whole database, and central applies it
     alongside every other facility's live changes.
   - Remove any record that must never reach central, such as training data, before enrolling.
     `SYNC_SNAPSHOT_MODE=schema_only` skips what is already there, but it defers rather than
     excludes: the first edit to one of those records sends it, and central takes it as a new
     record. The setting is read until the first load has completed, and again only if the
     saved position is lost or set aside (section 11).
   - Watch the facility database's CPU and disk while the load runs. The sender's own queue
     table is scanned and sorted every five seconds until it drains, and upstream has no index
     on it, so a large load keeps that scan going for as long as it lasts.
   - Do not upgrade the facility until the load has finished: a migration that changes a table
     the load is still reading waits for it, and the clinic's saves to that table wait too.
   - Record the go-live date: set `var.site.sync-go-live-date` in the facility's site package
     to the day of this first start (`YYYY-MM-DD`) and deploy that site release with it. It
     becomes the `liberiaemr.sync.goLiveDate` global property, which the reporting ETL copies
     into `mamba_fact_emr_ops_sync_status`. Records created before it came in the initial
     load, so the sync timeliness indicator (EMR-OPS-005) leaves them out instead of counting
     them late; while it is empty, the facility's sync backlog reads as not applicable. Set it
     once. If the start slips, correct it in the next site release: until then, records
     created between the recorded date and the real start count as late. Central does not
     see a facility's global properties, so the same date also goes into central's record of
     the facility when central gets per-facility content (LE-339).
6. **Check.** The sender logs `Started Application`; the receiver logs
   `Entity: ..., source=<code>` as the facility's changes arrive; Prometheus at central shows
   `sync_cert_not_after_seconds{identity="<code>"}`. The first load is finished when the sender
   has logged `Snapshot ended with SnapshotResult [status=COMPLETED`, the facility's
   Prometheus shows `openmrs_dbsync_watcher_db_events` and `openmrs_dbsync_watcher_errors` at 0,
   and `queue stat` shows nothing waiting for the receiver, with `ReceiverErrors`,
   `ReceiverConflicts` and `SyncDeadLetters` quiet. `qa/sync/verify-initial-load.sh` rehearses
   this on staging and compares the record ids in every synced table at both ends.

## 2. Remove or revoke a facility

The receiver cannot read a message signed by a key it no longer holds: such a message fails,
restarts the receiver for each of its 10 delivery attempts, and ends in DLQ. So the key is
removed only after the facility's messages have drained.

- **Closing a facility:** stop its sender, wait until the subscription queue is empty, then
  re-render the enrolment without it, remove its `-pub.asc` from `RECEIVER_CERTS_DIR/pgp/`, and
  restart the broker and the receiver. That removes its broker address, so
  `SyncFacilitySilent` clears within three days; until the enrolment is re-rendered the alert
  keeps firing for it, so silence it in Alertmanager for as long as that takes.
- **Stolen or compromised server:** revoke its certificate at once (section 3); the broker
  refuses it from then on, even though the facility cannot be reached. Then decide what to do
  with its messages already queued at central. If they can still be trusted, let them drain
  before removing its key. If not, stop the receiver, export them as evidence, then remove its
  key and enrolment and start the receiver:

  ```bash
  central stop sync-receiver
  scripts/sync/broker-admin.sh --admin <admin dir> consumer \
    --destination 'queue://openmrs.sync.topic::DB-SYNC-REC.DB-SYNC-RECEIVER' --filter "_AMQ_VALIDATED_USER='<code>'" \
    --break-on-null --receive-timeout 5000 --data <code>-queued-$(date +%Y%m%dT%H%M%S).xml
  ```

  Repeat with a new file until none are left. Removing the key while they are still queued
  would make each one restart the receiver 10 times, stopping sync for every facility for
  minutes per message.

  The receiver may already have taken some of its messages in. The broker's own record of who
  sent them is gone by then, and the facility code inside a message is written by the sending
  server: dbsync checks the signature but not that the code matches the key that signed it
  (sync-eip.md 7.2). A stolen server can therefore label its messages as another facility, so go
  by arrival time and treat the code as a hint. List what arrived since the compromise in the
  management schema (`central exec db mariadb -u <SYNC_MGMT_DB_USER> -p <SYNC_MGMT_DB_NAME>`),
  review it with the security reviewer, and remove what is not trusted:

  ```sql
  SELECT 'waiting' AS queue, id, date_created, model_class_name, identifier,
         JSON_VALUE(entity_payload, '$.metadata.sourceIdentifier') AS labelled
  FROM receiver_sync_msg WHERE date_created >= '<when the compromise may have started>'
  UNION ALL
  SELECT 'retrying', id, date_created, model_class_name, identifier,
         JSON_VALUE(entity_payload, '$.metadata.sourceIdentifier')
  FROM receiver_retry_queue WHERE date_created >= '<when the compromise may have started>';
  ```

## 3. Replace the revocation list

`SyncCrlStale` fires when the loaded list has a quarter of its validity left; a revocation
needs a new list straight away.

1. Get the new `crl.pem` from the MOH ICT Unit and check it against the CA:
   `openssl crl -in crl.pem -CAfile "$BROKER_CERTS_DIR/public/certs/ca.pem" -noout` prints
   `verify OK`.
2. Copy it to `"$BROKER_CERTS_DIR/public/crl.pem.new"`, readable by uids 1001 and 10001, then
   swap it in atomically: `mv "$BROKER_CERTS_DIR/public/crl.pem.new" "$BROKER_CERTS_DIR/public/crl.pem"`.
3. The broker restarts itself within seconds. Facility connections drop for a moment and
   senders retry; `SyncPushErrors` may fire briefly at facilities. A list that does not verify
   against the CA is not loaded and `SyncCrlInvalid` fires; one that has already lapsed is not
   loaded either, and `SyncCrlStale` stays raised.

## 4. Rotate certificates and keys

- **Facility certificate** (`SyncCertExpiresIn90Days` for its identity): issue a new one with
  the same subject, replace `client.p12` and `client.pass` at the facility, and
  `facility restart sync`. Re-render the enrolment at central so the expiry exporter sees the
  new date.
- **Broker certificate:** replace `broker.p12` and `broker.pass`, keeping every host name
  facilities use in its names. Re-render the enrolment with the new `--broker-cert`, then
  `central restart artemis`. Facilities trust the CA, so nothing changes there.
- **A facility's PGP key:** the receiver holds one key per facility, so the old and new cannot
  overlap. Stop the facility's sender (changes queue locally), wait until the subscription queue
  is empty, replace `<code>-pub.asc` at central and restart the receiver, then install the new
  `<code>-sec.asc` at the facility and start the sender.
- **The receiver's PGP key:** a planned outage, because every facility encrypts to it.
  1. Stop every sender you can reach and let the subscription queue drain.
  2. Re-render the enrolment without every facility that does not yet have the new
     `sync-receiver-pub.asc` installed, and restart the broker. The broker then refuses those
     facilities instead of accepting messages the receiver could no longer read.
  3. Replace `sync-receiver-sec.asc` and restart the receiver.
  4. As each facility gets the new public key, restart its sender and enrol it again.

  Keep the old private key in MOH ICT custody: a message encrypted to it that reaches DLQ can
  only be read with it.

## 5. Upgrade from the interim broker

The interim `apache/activemq-artemis` broker used a password and an unencrypted journal on
the `artemis-data` volume; this broker uses a new `broker-data` volume.

1. Stop every facility's sender; changes queue locally.
2. Wait until the old broker's receiver subscription is empty, so nothing is left in its journal.
3. Re-render the enrolment with this release's `scripts/security/render-broker-config.sh` (it
   adds the operator permissions sections 2 and 7 use) and deploy (`central up -d`).
4. Start the senders again, then delete the old journal:
   `docker volume rm liberiaemr-central_artemis-data`.

## 6. The sync service accounts

The sender and the receiver sign in to their OpenMRS instance with dedicated accounts, never
`admin`. The national content package defines both roles
(`content-liberia-national/.../roles/roles-national.csv`) and the backend image loads it, so they
exist after the first boot; check they carry exactly these privileges:

| Role | Privileges | Used by |
| --- | --- | --- |
| `Sync Sender` | View Administration Functions | the facility sender (platform version at start) |
| `Sync Receiver` | View Administration Functions, Get People, Get Patients, Get Patient Identifiers, Get Users, Manage Search Index | the central receiver (platform version, cache and search index updates) |

Create a user for each with a generated password and that role alone, set `SYNC_REST_USER`
and `SYNC_REST_PASSWORD` in the env file, and apply it with `up -d`. A receiver missing a
privilege logs `statusCode: 403` for `cleardbcache` or `searchindexupdate`, and synced patients
then do not show up in search at central.

At central, load the roles of a release together with its `liberiaemr` module, or before it, never after. The
backend image holds both, so an ordinary upgrade does this.

## 7. Dead letters: `SyncDeadLetters`

The receiver failed on a message 10 times, restarting each time, and the broker set it aside
so the rest could flow. The message is not in the national record.

1. Find the cause: `central logs sync-receiver | grep 'An error occurred, cause'`.
2. Fix it: a receiver bug, a malformed payload, or a message signed by a key the receiver no
   longer holds (section 2). A record that fails to apply at central, such as missing metadata,
   does not come here; it waits in the retry queue and raises `ReceiverErrors`.
3. Check the record has not changed since. dbsync applies a message over whatever central
   holds, so replaying an old message after newer updates to the same record have applied
   silently turns the record back. The dead letter itself is encrypted; the receiver's log line
   `Entity: ..., identifier=<uuid>` just before its error names the record, when the message got
   that far. If newer updates for the record have applied, or the record cannot be identified,
   do not replay: export the message as below and have the facility save the record again,
   which sends it in full. (The receiver acknowledges messages one at a time, so messages behind
   a failing one keep applying while it is retried; that is why this check matters.)
4. Otherwise replay one message at a time, so a message whose cause is not fixed does not
   restart the receiver another 10 times:

   ```bash
   scripts/sync/broker-admin.sh --admin <admin dir> transfer --source-queue DLA::DLQ \
     --target-topic openmrs.sync.topic --message-count 1
   ```

   It keeps its signature, so the receiver checks it again like any other message. A message
   that cannot be fixed is exported as evidence, and the reason recorded:

   ```bash
   scripts/sync/broker-admin.sh --admin <admin dir> consumer --destination queue://DLA::DLQ \
     --break-on-null --receive-timeout 5000 --data dead-letter-$(date +%Y%m%dT%H%M%S).xml
   ```

   The export stops after 1000 messages; repeat with a new file until `queue stat` shows none.

`qa/sync/verify-receiver-failure.sh` and `qa/sync/verify-hardening.sh` exercise this section.

## 8. Conflicts: `ReceiverConflicts`

Central's copy of a record was changed outside sync, so a facility's update to it is held back,
along with every later update to that record (which also raises `ReceiverErrors`). Central is
meant to be read-only for clinical data, so also find out what changed it. The procedure is
dbsync's own, from its README ("Conflict Resolution In The Receiver" and "Updating Entity
Hashes"). The receiver runs it by itself for decisions recorded on the Sync conflicts page;
`scripts/sync/conflicts.sh` runs the same steps by hand.

### On the Sync conflicts page

1. At central, choose **Review** on the conflicts tile of `Sync status`, or open
   `/openmrs/spa/sync-conflicts`. The page needs the `Sync Conflict Reviewer` role, which
   reads patient records: give it only to named reviewers, not to every `Sync Administrator`.
2. **Review** shows the facility's version next to central's. Central's `changedByUuid` names
   the account that changed it. The facility shown is the one the sender claims (sync-eip.md
   7.2).
   For a private consultation the page shows which fields differ and *Not shown* for their values. Agree the
   right version with the provider at the facility (step 3).
3. Agree the right version with the clinical owner at the facility and record it with a reason
   naming who you agreed it with, never the patient. "Central's change is right" means the
   facility makes the same change; until then central holds the facility's version.
4. The receiver applies decisions inside `SYNC_CONFLICT_WINDOW` (01:00 to 05:00 UTC by default),
   once every conflict in the table is decided. It stops, runs dbsync's hash updater, removes
   the rows (clearing the alert) and starts again; held updates apply about two minutes later.
   If none was held, have the facility save the record again. A failed run reopens the
   conflicts, shows the failure on the page and waits for the next night.

Decisions are kept in `liberiaemr_sync_conflict_decision`. A large table such as `obs` can keep
the receiver down for a while, so keep the window at a quiet time. On a central database created
before this page, run the grant in `initdb/10-sync-mgmt-db.sh` by hand once.

### By hand

When `SYNC_CONFLICT_WINDOW` is empty, or a conflict has to be applied before the window:

1. `scripts/sync/conflicts.sh list` shows each queued conflict's table, UUID, how many updates
   are waiting behind it, and whether it is still open.
2. Decide which version of the record is right, with the clinical owner at the facility. The
   facility is the record's source: if central's change was the right one, make it at the
   facility too. The conflicting payload stays in the management database; do not copy it out.
3. Resolve every conflict `list` queues for that table, naming each one you reviewed, including
   any left as "resolved, not removed" by an interrupted run:

   ```bash
   scripts/sync/conflicts.sh resolve --table <table> --conflict <id>[,<id>...] --by "<name, role>" --reason "<why>"
   ```

   It refuses before touching anything if the compose and env files no longer describe the
   deployed receiver. It then stops the receiver, and refuses again if the table's queued
   conflicts are not exactly those you named (dbsync's hash updater needs all of them resolved).
   It marks them resolved, runs the hash updater for that table as a one-off container, removes
   those rows (which clears the alert and the stored payloads), and starts the receiver again if
   it was running. If the hash update fails or the
   run is interrupted, the conflicts are reopened and the same command can be run again. The
   decision goes to the host's syslog under `liberiaemr-sync-conflicts`; record it in the
   incident log too, and never put a patient's name or identifier in the reason.

   The receiver is down while the hash updater scans the whole table: seconds for a small
   table, much longer for `obs` on a large central, and `ReceiverDown` fires after five
   minutes. Run it at a quiet time, from the directory the stack was started in, and inside
   `tmux` or `screen` so a dropped connection cannot interrupt it.
4. dbsync does not apply the conflicting update itself. Updates waiting behind it apply on the
   receiver's first retry run, about two minutes after it starts, and each carries the whole
   record. If none was waiting, have the facility save the record again.

The hash updater accepts central's current copy of every row in the table, so any other change
made at central to that table is no longer detected, including one no facility has updated over
yet and which `list` therefore cannot show. Find out what changed central (step 2) before
resolving, and resolve a table at a time rather than waiting for conflicts to collect.
`qa/sync/verify-conflict-review.sh` exercises the page and the receiver applying a decision;
`qa/sync/verify-conflict-resolution.sh` exercises the procedure by hand.

## 9. Alert delivery

Alerts are delivered by email, webhook or both, set in the env file of each stack:
`ALERT_EMAIL_TO` (comma-separated), `ALERT_EMAIL_FROM`, `ALERT_SMTP_SMARTHOST` (`host:port`,
STARTTLS required unless `ALERT_SMTP_REQUIRE_TLS=false` for a relay on a trusted network),
`ALERT_SMTP_USER`, `ALERT_SMTP_PASSWORD`, and `ALERT_WEBHOOK_URL`. Apply a change with
`central up -d alertmanager` (or `facility`), then send a test alert and confirm it arrives:

```bash
central exec alertmanager amtool --alertmanager.url=http://127.0.0.1:9093 alert add SyncDeliveryTest severity=info
```

`qa/sync/verify-alert-delivery.sh` exercises this section.

## 10. A facility goes quiet: `SyncFacilitySilent`

Central has received nothing from the facility for three days. Either nothing was recorded
there, or its sync is stopped, cut off from the network, or refused at the broker (a revoked
or expired certificate). Ask the facility; its own `SyncSenderDown` and `SyncPushErrors` alerts
name the cause when its monitoring is reachable. A clinic closed for longer than three days
raises this too, and it clears on the first record after it reopens. A newly enrolled facility
is not flagged until it has been enrolled for three days.

## 11. Send a facility's records again

Needed when central lost records the facility had already sent, for example after central was
restored from an older backup, and when a sender was down for longer than the binary log is
kept (about 99 days): it then refuses to start because its saved position is no longer in the
log. A sender whose `/opt/eip` volume was lost does this by itself on its next start. Doing it
on purpose resends the facility's whole database, so do one facility at a time and at a quiet
time. Keep the old saved position under a dated name:

```bash
facility stop sync
facility run --rm --no-deps --entrypoint sh sync -c \
  'mv -T /opt/eip/.debezium "/opt/eip/.debezium.before-resend-$(date +%Y%m%d%H%M%S)" && ls -a /opt/eip'
facility start sync
```

Records central already has are applied again unchanged. Records that were deleted outright at
the facility since the sender last read are not resent, and stay at central. OpenMRS voids rather
than deletes, except for the reactions of an allergy: editing an allergy replaces them, so central can
then show the earlier ones as well. Check the load finished as in section 1 step 6, then remove the dated copy:

```bash
facility run --rm --no-deps --entrypoint sh sync -c 'rm -rf /opt/eip/.debezium.before-resend-<date>'
```

To go back instead, before the load has finished:

```bash
facility stop sync
facility run --rm --no-deps --entrypoint sh sync -c \
  'rm -rf /opt/eip/.debezium && mv -T /opt/eip/.debezium.before-resend-<date> /opt/eip/.debezium'
facility start sync
```

`qa/sync/verify-initial-load.sh` rehearses the same steps on staging.

### One table only

For a table that is new in `eip.watchedTables`. A sender with a saved position does not send the rows that were there before.
This puts each row of the table in the sender's own queue, and the clinic can keep working.

The reactions of allergies need it once, at each facility that was already syncing before LE-706. Central and the
facility must both run the new release first. With the sender running:

```bash
facility exec db sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" -e "INSERT INTO openmrs_mgmt.debezium_event_queue (table_name, primary_key_id, identifier, operation, snapshot, date_created) SELECT '\''allergy_reaction'\'', allergy_reaction_id, uuid, '\''r'\'', 0, NOW(3) FROM openmrs.allergy_reaction WHERE uuid IS NOT NULL ORDER BY allergy_reaction_id"'
```

Use the facility's own `SYNC_MGMT_DB_NAME` and database name if they differ. Running it twice does no harm. It is done
when `openmrs_dbsync_watcher_db_events` is back at 0 and nothing waits for the receiver.

Then compare the two ends. Central holds the reactions of every facility, so its count alone says nothing about one.
This lists each allergy with its reactions at both ends, and prints what differs for this facility's allergies:

```bash
pairs='SELECT a.uuid, r.uuid FROM allergy a JOIN allergy_reaction r ON r.allergy_id = a.allergy_id'
all='SELECT uuid, 0 FROM allergy'
facility exec -T db sh -c "mariadb -N -uroot -p\"\$MARIADB_ROOT_PASSWORD\" openmrs -e '$pairs UNION ALL $all'" > facility.tsv
central exec -T db sh -c "mariadb -N -uroot -p\"\$MARIADB_ROOT_PASSWORD\" openmrs -e '$pairs'" > central.tsv
awk -F'\t' 'NR==FNR { if ($2 == "0") own[$1]; else here[$2]; next }
  { there[$2] } ($1 in own) && !($2 in here) { print "only at central:", $2 }
  END { for (r in here) if (!(r in there)) print "not at central:", r }' facility.tsv central.tsv
```

- *not at central*: still on its way, or waiting in a retry queue (section 8).
- *only at central*: a reaction that was removed at the facility while its sender did not watch the table. Central would
  show it beside the present ones. Look at the allergy at both ends, then delete the row at central by its uuid.

Do this while nobody edits allergies, or run it again for the lines it prints. The two files name no client; delete
them afterwards.

## 12. Records every install shares

Every install creates the admin account, its person and name, the Unknown provider and the
admin provider with the same uuids, and central holds its own copies without a sync hash.
dbsync refuses such a record from a facility and retries it forever, so the receiver skips
them (`db-sync.excludedEntities` in `distribution/sync/receiver-application.properties.template`).
New rows attached to them still sync, so a name or attribute added to a facility's admin
person ends up on central's admin person.

A central that ran an earlier release may hold a retry item for one of them, left from an edit
to a facility admin account; it shows as `ReceiverErrors`. With the receiver stopped
(`central stop sync-receiver`), remove it in the management schema, then start the receiver:

```sql
DELETE FROM receiver_retry_queue WHERE
     (model_class_name = 'org.openmrs.eip.dbsync.model.UserModel' AND identifier = '82f18b44-6814-11e8-923f-e9a88dcb533f')
  OR (model_class_name = 'org.openmrs.eip.dbsync.model.PersonModel' AND identifier = '5f87c042-6814-11e8-923f-e9a88dcb533f')
  OR (model_class_name = 'org.openmrs.eip.dbsync.model.PersonNameModel' AND identifier = '5f897a68-6814-11e8-923f-e9a88dcb533f')
  OR (model_class_name = 'org.openmrs.eip.dbsync.model.ProviderModel'
      AND identifier IN ('f9badd80-ab76-11e2-9e96-0800200c9a66', '55bc2590-ceb2-4832-8148-d163fbdebee3'));
```

## 13. The sync status page

`Sync status` in the app menu at central shows, per facility, whether it is still sending, how
many records arrived in the last day and the last 7 days, when central last received from it
("Not in the last 7 days" beyond that), the reconciliation result, and when its certificate
expires. Totals since the broker started are not shown, because a broker restart resets them. Above that
it shows what is waiting at central: records still to apply, records retrying, conflicts to
resolve, records set aside, whether the receiver and broker are running, and any sync alert
currently firing. It reads central's own monitoring
(`LIBERIAEMR_SYNC_MONITORING_URL`, the central stack's Prometheus by default) and refreshes
every minute.

A facility is marked silent by the same rule as the `SyncFacilitySilent` alert: nothing for
three days, and only once it has been enrolled long enough for three days of silence to mean
something. A facility enrolled this week, or one whose counters were reset when the broker
restarted, reads as quiet rather than silent until then.

The page needs the `View Sync Status` privilege, which `Sync Administrator` carries along with
`Application: Administers System`, and so anyone with `Organizational: System Administrator`
(section 6).

At a facility that runs sync, the same menu entry shows that facility's own sender instead:
whether it can reach central, records waiting to be sent, records retrying, when it last picked
up a change, whether its first load is still running, and any facility alert firing, each
explained in plain words. It reads the facility's own monitoring, which runs with the `sync`
profile. A facility without that profile has none, so the menu entry is hidden there, and
opening `/openmrs/spa/sync-status` directly shows only a notice that sync status is not
available on this server.

Retries and conflicts are national totals, not per facility. dbsync records no sender on a
queued or failed record, so central cannot say which facility one came from; use
the Sync conflicts page (section 8) for the conflicts themselves. If the page says monitoring cannot
be reached, sync itself may be perfectly healthy: check the central `prometheus` service first.
If the facility view says monitoring cannot be reached, check the facility's `prometheus`
service. `qa/sync/verify-sync-status.sh` exercises the endpoint the page reads, at both ends.

The page itself is the `packages/esm-liberia-sync-status-app` frontend module, pinned in
`distribution/distro.properties`. The same frontend image runs at facilities, which is why the
page checks the endpoint rather than being left out of the facility image.

## 14. The Central Person Identifier

Central gives every patient record it receives a Central Person Identifier (sync-eip.md 2.5,
ADR 0005), and links records of one person across facilities without merging them. The
identity task runs on central's OpenMRS scheduler (`LiberiaEMR Identity Assignment`, under
Administration, Scheduler), every `liberiaemr.identity.intervalSeconds` (60 by default, set in the
national content package); a change to it applies without a restart. Two records link when they carry the same
Liberia National ID and their sex and date of birth agree; a National ID that matches while
they disagree is held as a possible match for a person to decide. A National ID added on a later
visit is checked the same way once it syncs, within a few hours at the default interval; a changed National ID on a
record already linked to others never moves the group, it is held for review. Nothing links on name and date of birth alone.

The identity data lives in the `openmrs_identity` schema, apart from the OpenMRS replica the
receiver maintains. `initdb/20-identity-db.sh` creates it on a fresh central; on a central
database that predates it, run the script's statements by hand once and restart OpenMRS, since
the module creates the tables at startup. The task then works through every existing patient at
`liberiaemr.identity.batchSize` a run; at the defaults (200 a minute) a million records take about 3.5
days, so raise it for the backfill and set it back after. Back it up with the
database (section 3 of backup-restore.md): the CPIs and links exist nowhere else.

`Sync status` shows how many people central knows, how many facility records carry a CPI, how
many are linked to a record at another facility, how many possible matches wait for review and
how many records still wait for a CPI. A record's own links are read at
`/ws/rest/v1/liberiaemr/identity/patient/<uuid>`, which needs the `View Identity Links`
privilege because it says which other facilities hold the person; no role carries it until the
MOH names the review queue's owner. `qa/sync/verify-identity.sh` exercises this section against
two facility stacks.

### Possible matches: the review queue

Pairs the National ID rule cannot settle wait in the review queue: the same National ID where sex
or date of birth disagree, and a National ID changed on a record already linked to others. The
`Review` link on the Sync status page's possible-matches tile opens `Possible matches`
(`/openmrs/spa/identity-review`). It lists the waiting pairs oldest first, with the facility of
each record and why it needs a person; opening one shows both records side by side, with name,
sex, date of birth and National ID marked where they differ.

The reviewer answers one question, whether the two records are the same person, and gives a
reason, without patient names or identifiers in it:

- **Same person** links them: the record under review becomes an alias of the other's person.
  On records already linked, nothing changes.
- **Different people** on records already linked separates the record under review from that
  person; any other records linked to the person stay linked. On records not linked, nothing
  changes, and the National ID rule never links or queues that pair again.

Nothing is merged, deleted or reused (sync-eip.md 2.5.2). Each change is a `cpi_event` naming the
reviewer and the review, and a later review can undo it the same way. A review is decided once;
a second reviewer acting on it at the same moment is refused. The page and its API
(`/ws/rest/v1/liberiaemr/identity/reviews`) need the `Review Identity Matches` privilege, because a
review shows two patients' details. Like `View Identity Links`, no role carries it until the MOH
names the queue's owner (ADR 0005); grant it to that role then.

## 15. Records missing at central: `SyncRecordsMissing`

Every night each facility's sender sends a digest of its records (table, uuid and creation day,
nothing clinical) over the broker, and central looks every one up (sync-eip.md 5.5). A record
central cannot find is a suspicion at first; once it is still absent six hours later, with
nothing queued for it at the receiver and no backlog on the broker, it is confirmed. The alert
names the facility, and the Sync status page shows the count in the Records checked column. The
records are safe at the facility.

1. See what is missing, by table and by the day the records were created; the day shows when a
   gap started:

   ```bash
   central exec db sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" openmrs_mgmt -e "SELECT table_name, day_created, COUNT(*) FROM liberiaemr_recon_missing WHERE facility = '\''<code>'\'' AND confirmed = 1 GROUP BY table_name, day_created ORDER BY day_created"'
   ```

2. Find the cause before resending: a sender that stopped capturing (`SyncCaptureStalled`), a central
   restored from an older backup, or a dead letter set aside (section 7).
3. Send the facility's records again (section 11). The gaps close by themselves as the records
   arrive, and the alert clears.

A facility enrolled with `SYNC_SNAPSHOT_MODE=schema_only` never sent what it held before
enrolment. Set `SYNC_RECON_SINCE` in its env file to when it was enrolled (`YYYY-MM-DD`, or
`YYYY-MM-DDTHH:MM` in UTC to be exact about the day) and apply it with `facility up -d sync`, so
those records are not reported.

`SyncReconDigestLate`: a facility has sent no digest for three days. Its sender logs each
attempt under `[recon]`; one refused by the broker means the enrolment predates reconciliation
(below). `SyncReconDown`: the check at central is not running; it runs inside the
`sync-receiver` container, which logs it under `[recon]` too, and needs central's monitoring,
from which it lists the enrolled facilities. A digest central cannot read is logged and
dropped; one it cannot record is tried again, and after five attempts set aside to `DLQ`
(`SyncDeadLetters`), where it can be deleted, as the next night's digest replaces it.

On a central enrolled before reconciliation, render the broker configuration again with the same
facility list (section 1) and restart the broker, so each facility has its `recon.facility.<code>`
queue. Until then digests are refused and the facilities try again every six hours; a facility
that cannot reach the broker at all tries every hour, before reading anything. `SYNC_RECON=false` in
either env file turns reconciliation off. `qa/sync/verify-reconciliation.sh` exercises this
section.

## 16. A facility stops capturing: `SyncCaptureStalled`

The facility's sender is running, but for over 15 minutes new records have been saved there
while its position in the database's binary log has not moved. Nothing saved since then is
being sent. The sender's own metrics cannot show this, so the `sync-capture` exporter at the
facility watches for it (distribution/monitoring/README.md).

1. Find the error the sender repeats: `facility logs --since 30m sync | grep -m3 ERROR`.
2. `bogus data in log event` (error 1236) at a position near the end of a binary log file
   means a power cut or hard stop tore the last event in that file. With `sync_binlog=1`
   (risk F11 in sync-eip.md) that event belongs to a transaction the database never
   committed, so no record is in it, but the sender cannot read past it. Send the facility's
   records again (section 11); the sender then starts from a clean position. The first load
   that follows does not raise this alert.
3. Any other error: fix its cause and restart the sender (`facility restart sync`). It resumes
   from its saved position and sends everything recorded since, provided the binary log still
   holds it (about 99 days).

Records are safe in the facility database throughout, and clinical work carries on as normal.
`SyncCaptureCheckBlind` means the exporter itself cannot see: it is down, or cannot sign in to
the database with the Debezium account. `qa/sync/verify-capture-stall.sh` exercises this section.

## 17. Placeholder metadata at central: `SyncPlaceholderMetadata`

A facility sent records that reference metadata central does not hold: a location, concept,
encounter type, visit type, encounter role, relationship type or programme. The receiver did not
park them. It inserted a placeholder row with the missing uuid and applied the records against
it: retired, retire reason `[placeholder]` (a programme is named `[Default] - <uuid>` instead), no
name, no parent. The records are intact, but they hang off metadata that reports and the
location hierarchy cannot read. The alert names the table; the reconciliation check at central
counts placeholders on every pass (sync-entity-coverage.md section 3, LE-373).

A missing patient identifier type or person attribute type gets no placeholder. Its records
park and retry under `ReceiverErrors`, and apply by themselves once the metadata is loaded.

1. List them. dbsync keeps a few shared rows of its own whose uuid starts `PLACEHOLDER_`;
   ignore those.

   ```bash
   central exec db sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" openmrs -e "SELECT uuid FROM <table> WHERE retire_reason = '\''[placeholder]'\'' AND uuid NOT LIKE '\''PLACEHOLDER%'\''"'
   ```

2. Find each uuid in the content packages (`grep -r <uuid> content-packages`, and the
   resolved values in each `variables.properties`). The usual causes:
   - **Central's image is older than the facility's.** Deploy central at the facility's release
     version. Central must never run older content (sync-entity-coverage.md section 3).
   - **A content change gave shipped metadata a new uuid.** A database that already held the old
     row by the same name cannot load the new one, and Initializer reports it only in the
     backend log. Shipped uuids are append-only; fix the content, then repair as below.
   - **The facility created it locally** (an admin added a ward, say). It must go into the
     facility's site package with the same uuid; central gets every site's locations (ADR 0012).
3. Back up the tables you are about to change, and check the file is not empty: a dump run
   against the wrong container writes a 0-byte file without failing loudly.

   ```bash
   central exec -T db sh -c 'mariadb-dump -uroot -p"$MARIADB_ROOT_PASSWORD" --single-transaction openmrs concept concept_name concept_numeric concept_description' > placeholder-repair-backup.sql
   ls -l placeholder-repair-backup.sql
   ```

   Then repair the placeholder **in place, keeping its uuid**: the records point at it, so deleting
   it or creating a new row orphans them. Shipping the metadata in content with that uuid does
   it: on the next start Initializer finds the row by uuid and fills it in, unretires it and
   sets its parent. For a **concept** that already has observations, Initializer refuses to
   change the placeholder's datatype (`ConceptInUseException`). Set the datatype and class the
   content declares first, then let Initializer do the rest. **Make every database change in this
   step, including retiring an older concept that holds the name (see the end of this section),
   before the backend restarts.** A restart in between loads the file too early: the rows fail,
   and Initializer still marks the file loaded, so step 4 has to be done again.

   ```bash
   central exec db sh -c 'mariadb -uroot -p"$MARIADB_ROOT_PASSWORD" openmrs -e "UPDATE concept SET datatype_id = (SELECT concept_datatype_id FROM concept_datatype WHERE name = '\''<Data type>'\'' AND retired = 0), class_id = (SELECT concept_class_id FROM concept_class WHERE name = '\''<Data class>'\'' AND retired = 0) WHERE uuid = '\''<uuid>'\'' AND retire_reason = '\''[placeholder]'\''"'
   ```

4. Make Initializer read the file again even if its content has not changed, because it records
   a file as loaded even when a row in it failed. Delete that file's checksum, for example
   `central exec backend rm /openmrs/data/configuration_checksums/concepts/concepts-mch.checksum`,
   and restart the backend (`central restart backend`). Check the log of **this** start only, as
   older failures stay in it: `central logs --since <time of the restart> backend | grep '<file>.*not saved'`
   should print nothing. If it prints the file, read the exception above that summary,
   fix its cause, and repeat this step.
5. The alert clears at the next reconciliation pass (`SYNC_RECON_CHECK_SECONDS`, 10 minutes by
   default) once the table has no placeholders left.

If the content row's name is already taken by another concept (the "new uuid" cause above),
Initializer rejects the row as a duplicate name. Retire or rename the other, older concept first,
and check whether any observations still point at it.

`qa/sync/verify-second-facility.sh --negative-control` raises a placeholder location on a staging
pair, and leaves it behind for this procedure to repair.

## 18. The dev pair

The facility dev server (`careysburg`) syncs to central dev. It is set up and checked by two
manual GitHub workflows, never by hand, and never against a production server: the certificates
are throwaway material from `scripts/security/gen-sync-certs.sh`, and the dev CA is kept on
central dev, readable by root only, so a later run reuses it.

- **Enable sync on dev** (`.github/workflows/enable-dev-sync.yml`, input `facility`, default
  `careysburg`) runs sections 1 and 6 end to end: it publishes the sync images, issues and
  installs the certificates, starts central with the broker and monitoring, creates both sync
  accounts (`scripts/deploy/dev-sync-user.sh`), turns on the facility's binary log and starts
  the sender, then proves a record travels by registering a test patient at the facility,
  waiting for it at central, and voiding it again (`scripts/deploy/dev-sync-proof.sh`). Each
  server's steps are `scripts/deploy/dev-sync-central.sh` and `dev-sync-facility.sh`; every step
  can be run again, and the pre-flight backs up the env file and the database first. It stops
  before touching a server if a secret it needs is missing (the list is in the workflow header).
- **Dev sync check** (`.github/workflows/dev-sync-check.yml`) is read-only: what runs on both
  servers, which sync settings are present, and whether the facility reaches central's broker.

The workflow serves one facility server (`DEV_HOST`). Do not run it with a second facility's
code: it issues broker and receiver material for that facility alone, replacing central's
enrolment and the receiver's PGP key, so every facility already enrolled stops syncing. Enrol
a second dev facility by hand with section 1, issuing its certificate from the dev CA in
`/etc/liberiaemr/sync-ca` on central and re-rendering the broker from the certificates in
`/etc/liberiaemr/broker-certs/public/certs/` with every facility listed.

A facility that cannot reach central on 61617 is the hosting provider's firewall in front of
central, not the servers (neither runs a host firewall): allow TCP 61617 from the facility
server's address there. The enable run does not fail on it; the sender captures and queues
until the port opens, then sends by itself. Run Dev sync check afterwards.

The CI deploy keeps sync running across releases: it publishes the sync images with every dev
build and fast-forwards each server's checkout to the deployed commit, so the compose file
matches the images. A checkout with local changes stops the deploy rather than being
overwritten. Run git on a dev server only as the deploy user (`DEV_USER`); a checkout touched
as root fails the next deploy's fetch with a permission error.

## 19. Upgrade a release across central and the facilities

**Central first, then the facilities one at a time.** dbsync's own guidance is to upgrade the
receiver before any sender, and the content rule says the same: a facility must never run
newer content than central, or its records reference metadata central lacks and land on
placeholders (section 17). Upgrading central first keeps both true throughout, because a
newer receiver and newer content at central accept what older facilities send. Each stack is
upgraded with the steps in [deploy.md](deploy.md) ("Upgrade"); this section is the order
around them and the sync checks between.

Facilities keep working and keep recording throughout. While central is down their messages
wait at the broker, or in their own queues while the broker restarts; nothing needs to be
stopped at a facility for central's upgrade.

1. **Before anything changes, at central.** No conflicts queued (`ReceiverConflicts` quiet,
   `scripts/sync/conflicts.sh list` empty) and no dead letters (`SyncDeadLetters` quiet):
   resolve them first (sections 7 and 8), because a hash rebuild after the upgrade refuses to
   run with conflicts queued. Check no facility is still in its first load (section 1); it
   waits until the load has finished.
2. **Find out whether the release changes synced rows.** Compare `war.openmrs` and the module
   versions in `distribution/distro.properties`, and any new liquibase changeset in our
   modules, with the last release. A platform or module upgrade whose migrations update rows
   in the tables the sender watches (`eip.watchedTables`) changes them at central outside
   sync, so dbsync's stored hashes no longer match and the next facility update to each such
   row becomes a conflict. A release that changes only content (concepts, forms, locations)
   does not. Note the tables, if any, for step 6.
   A table added to `eip.watchedTables` needs its existing rows sent once after step 5 (section 11,
   *One table only*).
   A new `sync.dbsync` or `war.openmrs` also needs the checks in sync-eip.md 1.8 run again:
   the patches in `distribution/sync/patches/` and streaming from MariaDB.
3. **Back up central:** the OpenMRS database, the management schema (`SYNC_MGMT_DB_NAME`), the
   identity schema, and the `receiver-state` and `broker-data` volumes, at the same point in
   time ([backup-restore.md](backup-restore.md)).
4. **Upgrade central** (deploy.md "Upgrade", with the central env file). The receiver waits for
   the backend to report healthy before it starts. Then check: the receiver logs `Started
   Application`, `ReceiverDown` and `SyncBrokerDown` are quiet, and the subscription queue
   (`broker-admin.sh ... queue stat --queueName DB-SYNC-REC.DB-SYNC-RECEIVER`) drains as
   facilities' waiting messages apply. Facilities may raise `SyncPushErrors` briefly while the
   broker restarts; their senders retry on their 30-minute cycle.
5. **Upgrade each facility, one at a time** (deploy.md "Upgrade", with `--profile sync`), backing
   up its database, management schema and `sync-queue` volume together first. The sender stops
   with the stack and resumes from its saved position, so what was recorded during the window
   follows once it is back. Check its records arrive at central (`Entity: ..., source=<code>`
   in the receiver log) before moving to the next facility.
6. **After every facility is on the release**, if step 2 found synced tables changed: conflicts
   raised since step 4 for those tables are expected. Resolve them as in section 8, then rebuild
   the hashes for those tables so later updates apply cleanly. With the receiver stopped:

   ```bash
   central stop sync-receiver
   central run --rm --no-deps -e SYNC_HASHES_UPDATE=true -e SYNC_HASHES_UPDATE_TABLES=<table>[,<table>...] sync-receiver
   central start sync-receiver
   ```

   The run logs `Successfully updated entity hashes` and exits. It accepts central's current
   copy of every row in those tables, so it also hides any other change made at central to
   them; it is safe only because central is read-only for clinical data (sync-eip.md 1.8c).

**Rolling back.** Roll facilities back before central, never central below any facility's
release, for the same content reason. Restoring central's database from the step 3 backup loses
what arrived since; send those facilities' records again (section 11).

A sender from before LE-706 does not watch the reactions of allergies. While a facility runs one after a rollback, the
reactions that it removes are not removed at central. After the next upgrade, run the step *One table only* of section 11 there
again, with its comparison. The same holds when a facility's database is restored from an older backup.

This order has not yet been rehearsed on a staging pair; do that before the first production
upgrade.

## 20. A facility cannot reach central: `SyncCentralUnreachable`

The facility's sender has failed its own check of the broker connection for 15 minutes. It
fires whether or not anything is waiting to be sent, so a link that broke overnight shows
before the day's records queue behind it. The facility's Sync status page says the same
("Not connected"). Records wait at the facility and go once the link returns; clinical work
carries on as normal.

Find the reason in the sender's log: `facility logs --since 30m sync | grep -m3 -i -E 'ssl|connect|refused|timed out'`.
A facility on HTTPS (`ARTEMIS_URL=ssl://artemis:61617`) reaches central through its
`sync-tunnel` service, so read that log too: `facility logs --since 30m sync-tunnel`.

- **Timed out, or no route.** The internet link is down, or a firewall is in the way. On
  HTTPS, check the facility host reaches central's EMR: `curl -sS -o /dev/null -w '%{http_code}\n' https://<central host>/`.
  If it needs a forward proxy, set `SYNC_HTTP_PROXY`. A facility still on
  `ssl://<central host>:61617` needs that port open (`nc -vz <central host> 61617`); where
  the network allows only 443, move the facility onto HTTPS
  ([broker README](../../distribution/broker/README.md#reaching-it-over-https)) rather than
  asking for the port.
- **Connection refused,** for a facility still on 61617: central's broker is down, and
  `SyncBrokerDown` fires at central.
- **Certificate errors in the tunnel's log.** The network inspects TLS and re-signs central's
  web certificate. Give the tunnel that network's CA with `SYNC_TUNNEL_CA_FILE`; it is trusted
  for the outer HTTPS only.
- **Certificate errors in the sender's log** (`PKIX`, `certificate_unknown`, `bad_certificate`,
  `expired`). Check the facility's certificate (section 4) and whether it was revoked
  (section 2). A "not yet valid" or "expired" error on a certificate that is in date means a
  clock is wrong: compare `date -u` on the facility host with central's, and set up time sync
  on whichever is off.
- **Unknown host.** `artemis` unknown in the sender's log means the facility's own
  `sync-tunnel` is not running, since that name is its alias: start it with
  `facility up -d sync-tunnel`. Central's host unknown, in the tunnel's log or for a facility
  still on 61617, means it does not resolve from the facility.

`SyncPushErrors` usually fires alongside it once records start failing. If the sender itself
is stopped, `SyncSenderDown` fires instead and this alert stays quiet.
