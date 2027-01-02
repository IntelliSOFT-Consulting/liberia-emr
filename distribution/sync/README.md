# Sync images (`liberia-emr-sync`, `liberia-emr-sync-receiver`)

Both sides of the unidirectional facility to central push: the dbsync sender (runs at
each facility) and the dbsync receiver (runs at central), from
[mekomsolutions/openmrs-dbsync](https://github.com/mekomsolutions/openmrs-dbsync) at the
tag pinned as `sync.dbsync` in `distribution/distro.properties`. One Dockerfile builds
both, selected with `--target sender` / `--target receiver`;
`scripts/build/build-distribution.sh` builds the pair. The design they implement is
[docs/architecture/sync-eip.md](../../docs/architecture/sync-eip.md); the route-level
contract is [integration/eip/routes/README.md](../../integration/eip/routes/README.md).

## Why they build from source

Stock dbsync 4.0.0 refuses to start against OpenMRS 2.8.x, and both ends of this
deployment run platform 2.8.10. `patches/0001-allow-openmrs-2.8.patch` widens the version
whitelist by one line; the patch header carries the justification and test evidence, and
`packages/modify-pr/.patches/` tracks the upstream PR
([mekomsolutions/openmrs-dbsync#12](https://github.com/mekomsolutions/openmrs-dbsync/pull/12))
that retires it.

`patches/0002-sync-allergy-reactions.patch` adds the table `allergy_reaction`, which stock dbsync does not
sync ([coverage](../../docs/architecture/sync-entity-coverage.md) §4.2).

When both are released upstream, delete the patches and switch this Dockerfile to the released
`-exe.jar`s from Mekom's Nexus.

## What the sender needs (facility)

- The facility database with the **binary log enabled** (the facility compose sets it).
- A **replication-privileged Debezium user** and a **management schema**, created on the
  first boot of an empty database by
  `distribution/compose/facility/initdb/10-sync-db-users.sh`; on an existing database,
  run its statements by hand once.
- The broker at central as `ARTEMIS_URL=ssl://<central>:61617`, where the host is one of
  the names in the broker certificate. Or over HTTPS on 443, where the network allows nothing
  else: `ARTEMIS_URL=ssl://artemis:61617` with `SYNC_CENTRAL_URL=https://<central>`, through the
  facility's `sync-tunnel` service ([broker README](../broker/README.md#reaching-it-over-https)). Plain `tcp://` and URL options are refused. Before
  central is reachable, a `file:` output endpoint (`SYNC_OUTPUT_ENDPOINT`) is upstream's
  QA-only testing mode.
- This facility's security material mounted at `/app/sync-certs`: `client.p12`,
  `truststore.p12` and their `.pass` files, and `pgp/` holding its own `*-sec.asc` plus the
  receiver's `*-pub.asc`, with `pgp.pass`. The sender publishes only to its own address,
  `sync.facility.<FACILITY_CODE>`.
- The environment contract in `docker-entrypoint.sh`; the entrypoint refuses to start
  with anything missing.

## What the receiver needs (central)

- The broker (the `artemis` service in the central compose, `distribution/broker/`).
- Its security material mounted at `/app/sync-certs`: `client.p12`, `truststore.p12` and
  their `.pass` files, and `pgp/` holding its own `*-sec.asc` plus every enrolled
  facility's `*-pub.asc`, with `pgp.pass`. A facility enrolled on the broker but missing
  from `pgp/` has every message rejected at signature verification.
- A **management schema** on the central database, created on first boot by
  `distribution/compose/central/initdb/10-sync-mgmt-db.sh`; by hand on an existing
  database. It holds the inbound queues, the conflict queue, retries, and the
  per-entity hashes.
- The environment contract in `docker-entrypoint-receiver.sh`.
- `conflict-decisions.sh`, which applies the conflict decisions recorded on the EMR's Sync
  conflicts page inside `SYNC_CONFLICT_WINDOW`: the entrypoint keeps the receiver as its
  child so it can stop it, run dbsync's hash updater for the decided tables and start it
  again (docs/runbooks/sync-operations.md section 8).
- Reconciliation (`recon/`, sync-eip.md 5.5), built into both images and started by both
  entrypoints beside the app. At a facility it sends a nightly digest of what the facility
  holds to its own broker queue; at central it compares every digest with the database, keeps
  the gaps in the management schema, counts placeholder metadata, and serves both on
  `:9103/metrics` (docs/runbooks/sync-operations.md sections 15 and 17). `SYNC_RECON=false` turns it off.
- A sync account (`SYNC_REST_USER`) with the `Sync Receiver` role only, and for the sender
  one with `Sync Sender` (docs/runbooks/sync-operations.md section 6).
- Its subscription queue, `DB-SYNC-REC.DB-SYNC-RECEIVER`, is declared by the broker, so
  messages wait there from the broker's first start, whether or not the receiver has
  connected (risk E11). Never change the clientId or subscription name in the receiver
  template without changing the broker enrolment to match.

## Security

Both apps run as uid 999 and connect over mutual TLS with a client certificate and no
broker password; the mounted material must be readable by that uid. The entrypoints pass
the keystore settings to Java through an argument file written with umask 077, so store
passwords never reach the process arguments. Payloads are PGP-signed
by the facility and encrypted to the receiver; neither side starts with encryption turned
off for the broker. Material shapes and a development issuer are in
`scripts/security/gen-sync-certs.sh`; production material comes from the MOH ICT Unit.

Open gap (sync-eip.md 7.2): dbsync binds each message to the facility key named in its
sender header, but it takes the facility code inside the payload as sent and has no setting to
compare the two, so an enrolled facility could still attribute records to another site. It is
recorded against control D2 in the security register.

The receiver is configured, within what dbsync offers, to:

- acknowledge each message on its own (`acknowledgementMode=4`, ActiveMQ's individual
  acknowledge). With upstream's client acknowledge, a message the receiver failed on was
  acknowledged along with the next one it applied while shutting down, so it was lost instead
  of redelivered and dead-lettered;
- never reply to a message (`disableReplyTo`), since `JMSReplyTo` is set by the sender;
- log its retry route and complex obs processor at WARN, because at INFO they write clinical
  payloads. dbsync still quotes part of a payload in a JSON mapping error, and at DEBUG it logs
  every payload, so central never runs with `SYNC_LOG_LEVEL=DEBUG` outside a test stack;
- skip the records every install creates with the same uuids (the admin account, its person and
  name, the Unknown and admin providers), which dbsync would otherwise refuse and retry forever
  (docs/runbooks/sync-operations.md section 12).

One consequence of the JVM-wide truststore: it replaces Java's default CA list inside the
sync containers. That is fine while `OPENMRS_BASE_URL` is the internal http address; an
https address signed by a public CA would stop verifying.

## Durable state

`/opt/eip` must be a named volume on both sides. For the sender it is the Debezium
offset and schema history (losing it makes the sender send every record again on its next
start); for the receiver, complex-obs staging. The queues live in each side's management
schema, and the broker journal holds in-flight messages; all of these are enumerated copies
of clinical data at rest (sync-eip.md section 7.4).

## Verifying (QA)

The full catalogue, with flags and what each needs, is [qa/sync/README.md](../../qa/sync/README.md).

- `qa/sync/verify-sender-capture.sh`: facility-only check, registration to captured
  payload, no PHI in logs.
- `qa/sync/verify-e2e-push.sh`: the full chain. A patient registered at the facility, then
  their visit, ANC encounter with an observation, programme enrolment, test order and drug
  order, each appears at central with the same UUID and content, and the sender watches
  exactly the tables the template declares. Acceptance criterion 1 of LE-35.
- `qa/sync/verify-sync-status.sh`: the national sync status endpoint the status page reads:
  it answers at central, its numbers match the broker and the receiver, a user without the
  View Sync Status privilege is refused, and a facility reports the page off.
- `qa/sync/verify-initial-load.sh`: a facility's first load. Starts the sender with no saved
  position and checks every record in a synced table reaches central, the database stays
  unlocked, shared install records are skipped, and a restart does not send everything again.
- `qa/sync/outage-drill.sh`: acceptance criterion 2. Cuts the broker link, registers a
  counted batch through the outage including container restarts, restores the link, and
  asserts every record lands at central exactly once with empty retry queues. Also
  asserts the binlog retention floor (risk F1), the one thing time compression cannot
  exercise, and that the binlog is flushed on every commit (risk F11).
- `qa/sync/verify-hardening.sh`: the broker's refusals, from real certificates over
  OpenWire (the apps' protocol): other facilities' addresses, the topic, subscriptions,
  missing, foreign and revoked certificates, wrong host names, removed enrolment, the
  admin certificate on the facility port, messages kept before the receiver connects, and
  unacknowledged messages kept in the dead-letter queue, replayable and exportable by
  facility. Also runs payloads through dbsync's own PGP services, including a sender header
  naming another facility. Runs in CI on every change to the sync security surface.
- `qa/sync/verify-compose-wiring.sh`: renders both stacks from the env examples and checks
  what the refusal suite assumes but never exercises: read-only certificate mounts that must
  already exist on the host, the broker publishing only 61617 on `ARTEMIS_BIND_ADDR`, and no
  stack defaulting payload encryption off. Runs in CI beside `verify-hardening.sh`.
- `qa/sync/verify-receiver-failure.sh`: against a running central, a message the receiver
  cannot apply is redelivered and dead-lettered rather than lost, while messages behind it
  apply and their reply requests are ignored.
- `qa/sync/verify-conflict-resolution.sh`: a real conflict resolved with dbsync's procedure;
  the alert clears, the facility's next change applies, and no payload reaches the log.
- `qa/sync/verify-conflict-review.sh`: a real conflict reviewed and decided through the
  EMR's endpoint, then applied by the receiver in its window with no one on the server; the
  decision is stamped applied, the waiting update lands, the alert clears, and refused
  decisions (another record, no reason, no privilege) change nothing.
- `qa/sync/verify-alert-delivery.sh`: alerts arrive by email over STARTTLS and by webhook.
  Runs in CI.
- `qa/sync/verify-identity.sh`: the Central Person Identifier across two facilities: every
  record gets one, a matching National ID links, a disagreeing one is held for review.
- `qa/sync/verify-reconciliation.sh`: a record removed from central's replica is found by the
  nightly digest, confirmed, alerted (`SyncRecordsMissing`), and closed once it arrives again.
- `qa/sync/verify-capture-stall.sh`: a sender whose position is torn stays up but stops
  capturing, and `SyncCaptureStalled` fires and then clears.
- `qa/sync/verify-second-facility.sh`: a second facility's records reach central on its own
  locations with no placeholder; `--negative-control` raises one.
- `qa/sync/verify-binlog-secrets.sh`: a fresh facility database's binlog holds no account
  password. Runs in CI.
- `qa/sync/verify-alerting.sh`: acceptance criterion 3. Provokes a real push failure,
  asserts the SyncPushErrors alert fires and is admin visible, and that it resolves on
  recovery (resolution rides the sender's 30 minute retry cycle).
