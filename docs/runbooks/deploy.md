# Runbook — deploy or upgrade an instance

## Preconditions

- Release tag published; images present in the registry.
- Release notes list the resolved versions (`distro.properties` at that tag).
- The **upgrade test passed in CI for this exact release** (see `qa/upgrade/`). A release
  that has only been clean-installed is not ready for a facility with patient data.
- A verified backup exists and its restore has been rehearsed.
- Maintenance window agreed with the facility.

## Facility deployment

```bash
cp distribution/env/facility.env.example distribution/env/facility.env   # first time only; then fill it in
./scripts/deploy/deploy-facility.sh --env distribution/env/facility.env
```

Set **`LIBERIAEMR_SITE`** in `facility.env` to this facility's site (`careysburg`,
`barnersville`, …). A release publishes the two site-bearing images per site,
`liberia-emr-backend-<site>` and `liberia-emr-frontend-<site>`, so two sites released at one
version never overwrite each other (LE-360). The gateway, sync, broker and cert-expiry images
carry no site content and keep one name. Compose falls back to the unsuffixed backend and
frontend names when `LIBERIAEMR_SITE` is empty; only CI and development builds publish those
(the dev server's `:latest`), so the deploy script refuses a release deploy without it.

**The site is baked into the image, not configured at runtime.** The backend and frontend
images carry one site package (`SITE_PACKAGE` in the backend Dockerfile; the frontend's
`config-site.json`). The unsuffixed images, the dev `:latest` included, are built with the
default site, Careysburg. Running them at another facility loads Careysburg's facility root,
locations, queues and cash points, and issues MOH Health Record Numbers with Careysburg's
prefix (`HRN-CBG`), which collide with Careysburg's own once both sync to central.
`facility.env` cannot correct this; `FACILITY_CODE` only names the facility to sync.

### Publish a version

A facility runs an exact version, never `:latest`. Until `release.yml` can publish (its
full-stack and upgrade tests are still to be written), a version is a build of `main` that
passed CI, given a number on Docker Hub:

1. Choose the build: the full commit of a merge to `main` whose CI run is green, and that has
   been tried on the dev server.
2. In GitHub, open **Actions > Publish a version > Run workflow**. Enter the version and the
   commit, and leave **dry run** on. It lists what it would publish.
3. Run it again with dry run off.

It copies the images without rebuilding them, so the version is exactly the build that was
tested. A published version is never changed: for a fix, publish the next number. It
publishes Careysburg's images and central's, which must run the same version. No other site can
be published this way, because builds of `main` carry Careysburg's content.

Until `release.yml` has published its first release, also set `FIRST_RELEASE_FROM` in
`release.yml` to the new version, so that release is tested as an upgrade from it.

**This is not a full release.** The upgrade test in the preconditions above has not run for such
a version. Use it for a first install. Before moving a facility that holds patient data to a
newer version, rehearse the upgrade on a copy of its database.

To move a facility to a newer version, change `LIBERIAEMR_VERSION` in its `facility.env`, take
a backup, and run `deploy-facility.sh` again.

### A site with no published release yet

Until a release publishes `liberia-emr-backend-<site>`, build the site's images on the server
and deploy them with `--local`. Set `REGISTRY` in `facility.env` to the same value the build
tags with (the build defaults to `intellisoftdev`), and `LIBERIAEMR_VERSION` to the build's
`--version`:

```bash
REGISTRY=intellisoftdev ./scripts/build/build-distribution.sh --version <version> --site <site>
./scripts/deploy/deploy-facility.sh --env distribution/env/facility.env --local
```

The build needs Docker, JDK 17, Maven and Python 3, and `OCL_API_TOKEN` for the MOH CIEL
collections. This is a staging instance, not a release deploy (ADR 0001): move it to the
published tag once one exists.

The script asks you to confirm the preconditions above, then pulls and starts the stack. It
does **not** take the backup and does not start sync. By hand, it is:

```bash
cd distribution/compose/facility
docker compose --env-file ../../env/facility.env pull
docker compose --env-file ../../env/facility.env up -d
```

The facility commands in the rest of this runbook run from `distribution/compose/facility`.

First boot on an **empty database only**: set `OMRS_CREATE_TABLES=true` in `facility.env`,
start, wait for the health check, then set it back to `false`. Leaving it true is how a
later restart surprises you.

Watch Initializer complete before declaring success:

```bash
docker compose --env-file ../../env/facility.env logs -f backend | grep -i initializer
```

The backend runs with `initializer.startup.load=continue_on_error`, so a metadata error does
**not** stop the boot and `/openmrs/health/started` answers healthy regardless. Read
`/openmrs/data/initializer.log` inside the backend container before declaring success. The
setting is deliberate — `fail_on_error` skips every domain after the first error; see
[demo-stack.md](demo-stack.md) "Known gaps".

### Password reset email

The `liberiaemr` module mails password reset links through an SMTP relay configured in the
env file — deployment state, never content. Set, in `facility.env` (or `central.env`):

| Variable | Value |
| --- | --- |
| `LIBERIAEMR_SMTP_HOST`, `LIBERIAEMR_SMTP_PORT` | the relay; `587` is STARTTLS, `465` SSL |
| `LIBERIAEMR_SMTP_USER` | the relay account; see the TLS note below before leaving it empty |
| `LIBERIAEMR_SMTP_PASSWORD_FILE` | preferred: a path **inside the container**, read verbatim |
| `LIBERIAEMR_SMTP_PASSWORD` | fallback when no file is mounted |
| `LIBERIAEMR_SMTP_FROM` | the sender address users see |
| `LIBERIAEMR_FRONTEND_URL` | the SPA address users' browsers reach, no trailing slash — the reset link is built from it |

**TLS depends on credentials.** The module switches on STARTTLS (587) or SSL (465) only when
both a user and a password are set. With an empty user it speaks plain SMTP on any port, so
the reset link crosses the network unencrypted — acceptable only for a relay on the same
host or a trusted network, and a relay that demands TLS on 587 will refuse it.

Neither compose file mounts a password file for the backend, so `_FILE` needs a read-only
bind or `secrets:` entry added for it. With no host set in the env file or in the
`liberiaemr.email.host` global property, no reset mail reaches anyone: acceptable on a dev
box, never at a facility. A user can reset only if their account carries an email
address. Details: [modules/liberiaemr/README.md](../../modules/liberiaemr/README.md).

### Locked sign-in

An account locks on the fifth consecutive wrong password. It opens only after more than
five minutes with no further sign-in attempt. Trying again while it is locked, even with
the correct password, and even at the five-minute mark, rejects the sign-in and starts
the five minutes over. A user who keeps retrying can stay locked for much longer than
five minutes. This is how OpenMRS 2.8 behaves; it is not a bug in the facility.
Evidence and the checks still to run:
[account-lockout-verification.md](../security/account-lockout-verification.md).

### Passwords that must be changed

A user whose account is marked with "Force Password Change" chooses a new password after signing in, and then goes on
as usual. Marked accounts, without passwords:

```sql
SELECT u.username, u.system_id FROM users u JOIN user_property p ON p.user_id = u.user_id
WHERE p.property = 'forcePassword' AND LOWER(p.property_value) = 'true' AND u.retired = 0;
```

Until then the server answers everything else with `403`, because the national content package sets
`liberiaemr.passwordChange.enforced` to `true`. Run the query before the upgrade that brings this setting, and after
marking accounts. Run it on the central server and at every facility. An account that a
service signs in with must not be on the list, because a service cannot choose a password. Look for the accounts in
`SYNC_REST_USER` and `LIBERIAEMR_REMOTE_USER`. The second one is an account on the central server.

An administrator without the mark can turn the waiting off with `liberiaemr.passwordChange.enforced` set to `false`. That
applies at once. A marked administrator cannot: the server answers `403` until the password is changed.
An upgrade can set it to `true` again, so first change the passwords that wait.

**Nobody can get in, because the administrators' passwords are not known.** First use "Forgot password?" on the login
page. It needs [mail](#password-reset-email) and an email address on the account. Without them, make the same link in
the database, on the server itself. The new password is then typed in the browser only, the password rules apply, and
the mark ends with it. Find the account first:

```sql
SELECT DISTINCT u.system_id, u.username FROM users u JOIN user_role r ON r.user_id = u.user_id
WHERE r.role = 'System Developer' AND u.retired = 0;
```

Then make a link that works once, for 15 minutes:

```sql
SET @token = LOWER(HEX(RANDOM_BYTES(32)));
INSERT INTO liberiaemr_password_reset_token (user_id, token, date_created, date_expires, voided)
SELECT user_id, @token, NOW(), NOW() + INTERVAL 15 MINUTE, 0 FROM users WHERE system_id = '<system id>' AND retired = 0;
SELECT ROW_COUNT() AS links, @token AS token;
```

`links` must be `1`. Open `https://<server>/openmrs/spa/login/reset-password?token=<token>` and choose the new password.
Who has the link has the account: do not send it or write it down. Afterwards sign in and set the other passwords from
there. Record why it was done.

**The setting is on, and the login app has no page for the new password** (an older pin). Turn the setting off as above.
If every administrator is marked, but one knows the password, remove the mark from that account. This does not help
when the password is not known. No restart is needed; sign in again afterwards:

```sql
DELETE p FROM user_property p JOIN users u ON u.user_id = p.user_id
WHERE p.property = 'forcePassword' AND u.system_id = '<system id>';
```

### Password age

A password must be changed at the first sign-in after 90 days, and cannot be one of the last three (LE-711). The user is
told from 14 days before. The change itself works as [above](#passwords-that-must-be-changed), and so do the ways back:
the reset link works for an old password too.

| Setting | National value | |
| --- | --- | --- |
| `liberiaemr.password.expiryDays` | `90` | `0` turns the limit off |
| `liberiaemr.password.noticeDays` | `14` | `0`: no notice |
| `liberiaemr.password.history` | `3` | the present password included; `0` turns it off |
| `liberiaemr.password.serviceAccounts` | empty | user names or system ids, divided by commas; set on each server |

**Before the upgrade that brings this, find the accounts that services use**, on the central server and at every facility.
They are `SYNC_REST_USER` of the same server and, on the central server, the `LIBERIAEMR_REMOTE_USER` of each facility.
By their roles:

```sql
SELECT DISTINCT u.username, u.system_id, r.role FROM users u JOIN user_role r ON r.user_id = u.user_id
WHERE r.role IN ('Sync Sender', 'Sync Receiver', 'Remote History Service') AND u.retired = 0;
```

Add any other account that a script or a monitor signs in with. Accounts of the database and of the mail relay are not
OpenMRS accounts and have no such limit. Background tasks inside OpenMRS do not sign in over the web and go on.

**Right after the upgrade**, set `liberiaemr.password.serviceAccounts` to these names, as an administrator with Manage
Global Properties. `curl` asks for the password:

```bash
curl -sS -u '<user name>' -H 'Content-Type: application/json' -d '{"value": "sync-sender, another-account"}' \
  https://<server>/openmrs/ws/rest/v1/systemsetting/liberiaemr.password.serviceAccounts
```

On a server where the [legacy pages](gateway-addresses.md) are on, Administration, Advanced Settings does the same. No
password that is there at the upgrade ends in the first 14 days, so there is time. The content packages leave this setting
alone, so a later upgrade keeps it. Still change these passwords by hand when somebody who knows them leaves.

**Check the list**, as an administrator with Edit User Passwords:

```bash
curl -sS -u '<user name>' https://<server>/openmrs/ws/rest/v1/liberiaemr/passwordaccounts
```

Each account has `serviceAccount`, `dateSet`, `ageInDays`, `mustChangeOn` and `daysLeft`. `dateSet` is empty for a password
from before the upgrade. Accounts on the list have no `mustChangeOn`.

**A service is refused.** It gets `403` with the code `liberiaemr.passwordChangeRequired`, and the backend log says once
`User <id> must change the password ... If a service signs in with this account, name it in
liberiaemr.password.serviceAccounts`. Add the name. It applies to the next request, and nothing has to be restarted.

**Password changes fail, and the backend log names `liberiaemr_password` or `liberiaemr_password_state`.** A table is
missing or damaged. Signing in still works. Set `liberiaemr.password.history` and `liberiaemr.password.expiryDays` to `0`, with
the call above. Passwords can then be changed again at once, and the reset links work.

Then make the tables again. The module does it when it starts, once its change sets are no longer noted as done. This forgets
the earlier passwords, and no account:

```sql
DROP TABLE IF EXISTS liberiaemr_password, liberiaemr_password_state;
DELETE FROM liquibasechangelog WHERE ID LIKE 'liberiaemr-2027-01-01-password%';
```

Restart the backend, and set the two settings back to `3` and `90`. Every password then gets a day of its own, as after the
upgrade.

**Existing passwords** are not asked for together. From the first sign-in after the upgrade they get a day each: the first
after 14 days, then one account a day, and closer together when there are more accounts than days. The same happens when
the limit is made shorter, when nobody has signed in for more than 14 days, and when the clock was wrong. A password that
had ended before stays ended.

**The clock.** When it goes back, for example after an empty battery, the server goes on with the last day it has seen,
and believes the new one after a week. Set the clock right all the same: links and lockouts use it too.

### A new password that does not sign in

A colon in a new password is refused since LE-688. Before that it was saved, but it could
not sign in. With letters such as "é", quotes of a phone keyboard or an emoji, only the login page failed; those
passwords work again once the login app with LE-688 is pinned.

Which accounts are affected cannot be looked up, because only a hash of the password is stored. When a user reports it,
set another password: with "Forgot password?", by an administrator, or with the link described
[above](#passwords-that-must-be-changed). If the account is locked, wait
[five minutes](#locked-sign-in) without trying first.

The password of an account that a service signs in with (`SYNC_REST_PASSWORD`, `LIBERIAEMR_REMOTE_PASSWORD` or its file) is
set in OpenMRS as well, so the same rule holds. Use only letters and digits there, at least 13, with both cases and a digit.
The settings files of the sync services do not carry other alphabets, and spaces at the ends can be lost.

### Sync to central

The sync service starts only with `--profile sync`, so a facility deployed with the commands
above does not sync. Set `DEBEZIUM_DB_PASSWORD` and `SYNC_MGMT_DB_PASSWORD` in `facility.env`
before the database's first boot, even if sync comes later: the sync database accounts are
created on that boot only. On a database that already exists, create them by hand with the
statements in `distribution/compose/facility/initdb/10-sync-db-users.sh`.

Enrol the facility first ([sync operations](sync-operations.md) section 1): that gives it
`SYNC_CERTS_DIR`, and central the matching enrolment. Then set `FACILITY_CODE`, `ARTEMIS_URL`,
`SYNC_CERTS_DIR` and the sync account in `facility.env`, and use the profile on every command
from then on, including the upgrade and rollback commands below.

The facility's network needs only HTTPS to central: with `ARTEMIS_URL=ssl://artemis:61617` and
`SYNC_CENTRAL_URL=https://<central host>`, sync travels inside
`https://<central host>/sync/broker/` ([ADR 0014](../adr/0014-sync-over-https-path.md)). Set
`SYNC_HTTP_PROXY` if HTTPS must go through a proxy, and `SYNC_TUNNEL_CA_FILE` if the network
inspects TLS. Pointing `ARTEMIS_URL` at `ssl://<central host>:61617` instead needs that port
open from the facility to central.

```bash
docker compose --env-file ../../env/facility.env --profile sync up -d
```

On its first start the sender sends every record already in this database, one facility at a
time; section 1 of the sync runbook covers what to check first and how to tell it has finished.

## Central deployment

Central runs its own backend and frontend images (`liberia-emr-backend-central`, which holds
every site's locations, and `liberia-emr-frontend-central`, both built by
`build-distribution.sh --site central`; see [ADR 0011](../adr/0011-central-composition.md) and
[ADR 0012](../adr/0012-central-site-locations.md)), the facility release's gateway, plus the
broker, the sync receiver and their monitoring, all in one stack. All images carry the release
version, so the pull below needs that release's central build to have been published as well as
its facility build:

```bash
cd distribution/compose/central
cp ../../env/central.env.example ../../env/central.env    # first time only; then fill it in
docker compose --env-file ../../env/central.env pull
docker compose --env-file ../../env/central.env up -d
docker compose --env-file ../../env/central.env up -d --no-deps --force-recreate prometheus alertmanager
```

The last line matters on every deploy after the first. Prometheus and Alertmanager mount their
configuration and alert rules from this checkout one file at a time, and a running container
keeps reading the file it started with after the checkout replaces it. `up -d` does not notice,
so without it a release's new or changed alerts never load (LE-373).

Before the first start, `BROKER_CERTS_DIR` needs the broker's enrolment (rendered by
`scripts/security/render-broker-config.sh` from MOH-issued material) and `RECEIVER_CERTS_DIR`
the receiver's certificate and every enrolled facility's PGP key; both stacks refuse to start
without them. `ARTEMIS_BIND_ADDR` is the one interface facilities reach the broker on. The same
first-boot rule for `OMRS_CREATE_TABLES` applies. Central must run the same release as its
facilities, since both hold the same metadata ([sync-entity-coverage.md](../architecture/sync-entity-coverage.md)
section 3). Enrolling an existing facility in sync is section 1 of the sync runbook, not a
redeploy. A **new site package** is different: central's backend image carries the locations of
the site packages it was built with (ADR 0012), so central must be redeployed from a build that
includes the new package before that facility syncs, and before central's next MFL sync (the MFL
sync runbook, section 2). Otherwise its records reference locations central does not hold.

## Upgrade

Where facilities sync, upgrade central before any facility and the facilities one at a time,
with the checks in section 19 of the [sync runbook](sync-operations.md). On a facility that
syncs, add `--profile sync` to the commands below, and do not upgrade while its first load to
central is still running (sync runbook section 1). Upgrading does not make a
facility enrolled before this release send its earlier records: it already has a saved position,
so nothing is backfilled. Send them with section 11 of the sync runbook.

**Private consultations (LE-351).** Upgrade central before any facility uses the *Private Consultation* form, and check that
central runs the new version. Central knows only after its upgrade that these records stay out of an import at another
facility. Give nobody the role *Private Consultation Provider* until then ([gbv.md](../metadata-specs/gbv.md), section 5).

**OpenMRS 2.8.10 (LE-695).** This release moves the platform from 2.8.8 to 2.8.10. It changes no database table, so the size of
the database does not add to the start time. Central goes first, as always. Central and the facilities may run different versions
of the two for some weeks: the tables that sync reads are the same. After the upgrade, check also that:

- the backend runs the new version:
  `docker compose --env-file ../../env/facility.env exec backend sh -c 'ls /usr/local/tomcat/webapps/openmrs/WEB-INF/lib | grep openmrs-api'`
  names `openmrs-api-2.8.10.jar`;
- a merge of two test clients keeps the conditions, allergies and dispenses of both.

The platform now keeps settings and the privileges of roles in memory. A change made in the pages or over REST works at once. A
change made with SQL can take up to an hour; restart the backend after it.

1. Announce the window; stop clinical use.
2. **Back up the database and verify the backup restores** — not just that the file exists.
3. `docker compose --env-file ../../env/facility.env pull`
4. `docker compose --env-file ../../env/facility.env up -d`
5. On a facility that syncs, and at central: `docker compose --env-file ../../env/<facility|central>.env up -d --no-deps --force-recreate prometheus alertmanager`,
   so monitoring reads this release's alert rules (see Central deployment above for why).
6. Watch migrations and Initializer complete.
7. Run the post-deploy checks below.
8. Release the instance back to clinical use.

## Post-deploy checks

- [ ] `/openmrs/health/started` returns healthy
- [ ] `docker compose logs module-check` ends with `OK: the liberiaemr module and its filters are running`
      ([module-check.md](module-check.md)); allow it two minutes after the start
- [ ] `qa/gateway/check-login-redirect.sh --base-url https://<host> --admin-ui off` passes: the
      legacy admin UI is blocked and no redirect goes to plain `http://`
- [ ] On the registration form, the address fields offer counties. If anything answers `404` that did
      not before, see [gateway-addresses.md](gateway-addresses.md) §4
- [ ] O3 loads and a test user can log in
- [ ] Login location list shows this facility's locations
- [ ] A patient can be searched and their chart opens
- [ ] MCH programme enrolments render
- [ ] Sync queue is draining (`docker compose logs sync`)
- [ ] Existing patient data is intact — spot-check records from before the upgrade

## Rollback

Images are immutable and versioned, so rolling back the application is a tag change. **The
database is not.** If migrations have run, rollback means restoring the pre-upgrade backup
and accepting the loss of anything recorded since. This is why step 2 is not optional.

```bash
# set LIBERIAEMR_VERSION to the previous release in facility.env, then:
docker compose --env-file ../../env/facility.env up -d
```

From OpenMRS 2.8.10 back to 2.8.8 the database does not have to be restored: the platform changed no table, and passwords are
stored in the same form. Check first that no other part of the release changed the database (`liquibasechangelog`, rows since the
upgrade). What was moved by a merge on 2.8.10 stays moved.

If the database is restored, turn appointment reminders off before the backend starts
([backup-restore.md](backup-restore.md), step 3).

On a facility that syncs, stop the sender before restoring (`docker compose --env-file
../../env/facility.env --profile sync stop sync`). Its saved position points past the restored
database, so after the restore set it aside as in section 11 of the [sync runbook](sync-operations.md)
before starting it again. The facility then sends its records again, and central applies the
ones it already has without conflict, which also means an edit made after the backup is
replaced at central by the restored version. Records created after the backup stay at central
although the facility has lost them.
