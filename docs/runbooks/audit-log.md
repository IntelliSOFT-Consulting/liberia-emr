# Runbook: reading the audit log

For the MOH ICT Unit: find out who created, changed or deleted a record on a LiberiaEMR
server, and when, and what the values were before and after. This is MOH ICT SOP control B3
("audit logs readable only by ICT Unit"); what the log records is control C1. Both are in
[moh-ict-sop-mapping.md](../security/moh-ict-sop-mapping.md).

**Rehearsal status:** sections 1 to 4 were run on a local throwaway facility demo stack
(LE-371): a global property and a location edited over REST, found in the viewer with their
old and new values, exported as CSV, and refused to a user without the role.
`qa/e2e/cypress/e2e/AuditLog.cy.ts` repeats that on every CI run. Not yet rehearsed on a live
facility or on the central server, or against a log of production size (section 6).

## Where things are

| What | Where |
| --- | --- |
| The log itself | table `auditlog_audit_log` in each server's `openmrs` database, written by the auditlog module |
| What is recorded | global properties in `content-liberia-national` `gp-audit.xml`: every entity type except `LoginCredential` and the OCL importer's bookkeeping; a deleted item's last state is kept |
| The viewer | **Audit log** in the app menu, `/openmrs/spa/audit-log` (`packages/esm-liberia-audit-log-app`) |
| Its API | `/ws/rest/v1/liberiaemr/auditlog` ([contract](../../modules/liberiaemr/README.md#audit-log-viewer)) |
| Who may read it | the **ICT Auditor** role (`content-liberia-national` `roles-national.csv`): `View Audit Log` shows the menu entry, `Get Audit Logs` is what the server checks. No clinical privileges and no person reads; O3 signs the officer in without them |

**Each server has its own log.** A facility's log is not synced to central
(`auditlog_audit_log` is not in `eip.watchedTables`), and central's log covers only what was
done on central. To investigate a change made at a facility, read that facility's log.

**Treat the log as PHI.** An entry holds the old and new value of every changed property, a
patient's previous name for one. Keep exported files on MOH devices only, and delete them
when the investigation closes.

## 1. Give someone access

1. Give the ICT officer's own named account the **ICT Auditor** role, never a shared account
   (control B4). Where the legacy admin UI is off (production, control D5), a system
   administrator does it over REST. The `roles` list **replaces** the account's roles, so
   include the ones it already has:

   ```bash
   # the account's current roles
   curl -su "$ADMIN" "https://<server>/openmrs/ws/rest/v1/user?q=<username>&v=custom:(uuid,roles:(uuid,display))"
   # every role and its uuid (the role resource has no search by name)
   curl -su "$ADMIN" "https://<server>/openmrs/ws/rest/v1/role?v=custom:(uuid,display)&limit=100"
   curl -su "$ADMIN" -H 'Content-Type: application/json' -X POST \
     -d '{"roles":["<existing role uuid>","<ICT Auditor uuid>"]}' \
     "https://<server>/openmrs/ws/rest/v1/user/<user uuid>"
   ```

   `$ADMIN` is `username:password` of an administrator, typed at the prompt with
   `read -s`, never saved in a script.
2. Do not add the role to a clinical account, and do not give an auditor a clinical role to
   "see more": reading the audit log and reading patient records are separate permissions.
3. The officer logs out and in again. **Audit log** appears in the app menu. The home page
   shows no dashboard ("The dashboard you are looking for does not exist"): the role reads no
   patient queue, by design, so the queue dashboard is hidden from it (LE-395). Open the app
   menu instead. An error notification on the home page is a fault; report it.

Someone who opens `/openmrs/spa/audit-log` without the role sees "You cannot read the audit
log", and the API answers `403`.

## 2. Find an entry

Open **Audit log** from the app menu. The newest entries are first, 50 to a page.

| Filter | Use it for |
| --- | --- |
| **From / To** | Whole days, in the server's time (Africa/Monrovia). Both ends are included |
| **User** | Username or system ID of the account that made the change. `System` in the table means no user was logged in: a scheduled task, the MFL sync, the first boot's content load |
| **Type** | What kind of record: *Patient*, *Person Name*, *Obs*, *Global Property*, *Location*, *User*, *Role* … Only types the log holds are offered |
| **Action** | Created, Updated or Deleted |
| **Hide entries saved as part of another** | A patient saved with a new name is one *Patient* entry with a *Person Name* entry under it; ticking this lists only the first |

Choose the filters, then **Apply filters**. The count above the table is how many entries
match.

**Identifier** is the record's database id, or a global property's name. To match it to a
record, note the id and look the record up in the application, or ask a database
administrator for the row with that id in the matching table.

## 3. Read an entry

Select a row. The panel beside the table shows:

- who made the change, when, and the full class name;
- for **Updated**: each changed property with its **Previous value** and **New value**. A
  value shown as *(none)* was empty;
- for **Deleted**: the item's **last state before deletion**, every property as it was;
- for **Created**: nothing more. A creation records who and when; the values are the
  record's current ones;
- **Saved with it**: entries saved in the same change, such as a person's names and
  addresses, each with its own values. From one of those, **Open the entry this was saved
  with** goes to the parent.

A value shown as **Redacted** is withheld by the server, whoever asks: a password, salt,
token or key, or any value of a global property named like one (the SMTP password, for
example). Changes to *password policy* settings such as `security.passwordMinimumLength` are
shown.

## 4. Export to CSV

**Download CSV** saves the entries matching the **applied** filters, newest first, up to
50,000 rows. One line per entry; the `values` column lists `property: previous -> new` for
an update and `property = value` for a deleted item's last state. A cell that a spreadsheet
would run as a formula starts with `'`.

For more than 50,000 entries, narrow the dates and export in parts. The response headers
`X-Total-Count` and `X-Truncated` say whether a file stopped short; the page's count says the
same before you download.

## 5. What the log does not show

Know these before you conclude from an empty result:

- **Logins.** There is no login entry. A sign-in shows only as an **Updated** *User* entry,
  with no user (nobody was signed in yet), whose `userProperties` change
  `lastLoginTimestamp`. A failed sign-in to an existing account shows the same way with
  `loginAttempts` going up; one with an unknown username leaves nothing.
- **Reads.** This log holds creates, updates and deletes. Who opened a client's record is in the log of opened
  records, section 8.
- **Passwords.** A password change leaves no entry: `LoginCredential` is excluded, because its
  rows would hold password hashes.
- **Writes that bypass OpenMRS's data layer**: direct SQL, Liquibase migrations, the reporting
  ETL, and at central the sync receiver, which writes records arriving from facilities
  through its own layer. A record that came from a facility was logged, if at all, at that
  facility.
- **Creation values.** A *Created* entry has no values; see the record itself.

## 6. Size and retention

The log is never purged: the module has no retention setting, and nothing in LiberiaEMR
deletes from it. A first boot that loads the concept dictionary writes about 114,000 entries
(30 MB); after that it grows with clinical activity. It is in every database backup and, at a
facility, in the binary log, which the disk sizing must allow for.

The viewer pages and filters on the server, using indexes the liberiaemr module adds on date,
type and parent entry, so a large log stays browsable; a count over a very wide filter can
still take seconds. Do not delete rows to save space: retention (control C2) is at least three
months, and an audit log with gaps is not evidence. Archive and purge only under a written MOH
retention decision, which does not exist yet.

## 7. When the page says the log is not recorded

"The audit log is not recorded on this server" (API `503`) means the auditlog module is not
running. Check **System Administration → Manage Modules** for *Audit Log*; its absence means
the backend image was built without it (`distribution/backend/Dockerfile`, stage 2b), and
nothing has been recorded since. Escalate: control C1 is failing on that server, not only the
viewer.

## 8. Who opened a client's record

**Opened records**, the second view of the **Audit log** page, answers "who opened this client's record, and when"
(LE-717). The same people read it: the **ICT Auditor** role (`Get Audit Logs`). How it works and why is in
[ADR 0018](../adr/0018-opened-records.md).

**Rehearsal status:** tested in CI and, for its table, on a local MariaDB. Not yet rehearsed on a live server.

### What a line says

One line covers what **one user** opened of **one client** in **one sitting**. A sitting ends when that user has opened
nothing of that client for 15 minutes. An open chart asks the server again by itself from time to time, which keeps the
sitting going. So **Last** can be later than the moment the user last looked, for example when a chart was left open.

| Column | Meaning |
| --- | --- |
| **First / Last** | The first and the last answer of the sitting, in the server's time |
| **User**, **Roles at that time**, **Location and facility** | Who, with the roles and the sign-in location of that moment |
| **Client** | The client's UUID. Names are not shown, and not kept in the log |
| **Record** | *Client's record*, or one record of a kind that has lines of its own |
| **How** | *Application page*, *Server, REST* or *Server, FHIR* (another program), *Export or print*, *Older page* |
| **Answers** | How many answers the server gave in the sitting |

Read **Answers** before you conclude. Opening a chart makes dozens of answers. A page that lists clients can ask for one
or two details of each, so a line with one or two answers often means that the client was only in a list.

### Search

1. Type at least one of these, then **Search**: the client's whole identifier or UUID, the user, the dates.
   After a merge, search for the client who is left: the lines of the merged records are found too, each with the UUID of
   its time. An identifier that is no longer in use also finds its client. If it was once given to somebody else by
   mistake, lines of both can appear, so compare the UUIDs.
2. **Older** and **Newer** turn the page. There are 50 lines on each.
3. To see who the client is, ask somebody who may read client records. The ICT Auditor role does not.

**Each search is written to the audit log**, as type `ViewLogRead`, with who searched and for which client and user.

**Some kinds of records have lines of their own**: HIV, SRH and Private Consultation. The server shows such a line only to
a reader who may view such a record. The results page counts as opening each such record that has an answer to one of the
tests on it. For everybody else the page says, in the same words for every client, that some kinds
are left out. That note tells nothing about the client. Do not ask a colleague with more rights to look for you: a request
about such a record goes to the person in charge, in writing.

### What is not in it

Searches for clients and working lists are not opened records. Background jobs, sync and the answers that central gives
to a facility's *External records* are not in it either; those last ones are in the audit log, as `RemoteHistoryAccess`.
Whatever else the account of a facility opens on central has its lines, like those of any user.

### Settings

An administrator changes them over REST (`systemsetting`) or in the older administration pages. The change is in the audit log.

| Setting | Shipped | |
| --- | --- | --- |
| `liberiaemr.viewLog.sittingMinutes` | `15` | Minutes without an opening that end a sitting. 240 at most: a longer time counts as 240 |
| `liberiaemr.viewLog.retentionDays` | empty: nothing is removed | Lines older than this many days are removed once a day. 90 at least: with less nothing is removed, and the backend log has an `ERROR`. Set it only on a written decision of the MOH (control C2: at least three months) |

Each clean-up is written to the audit log, as type `ViewLogCleanup`. Nothing else changes or removes a line: no page, no
REST address and no role.

### Size

A line takes about 300 bytes with its indexes, measured with 1.5 million lines on MariaDB. A facility where 60 users
open 2,000 records a day writes about 220 MB in a year. It is in the database backup.

### When lines may be missing

A line is written within a second or two after the answer, and a failure to write never stops the work. What cannot be
written is tried again until it can. If anything is lost all the same, you are told how much:

- the page says **The latest lines may be missing** while writing fails;
- the backend log has an `ERROR` that names *the log of opened records*;
- the administrators get an OpenMRS alert, and the audit log an entry of type `ViewLogGap`.

Look at the disk space and the database first (`docker compose logs --tail 200 backend`). After a power cut, the last
seconds before it can be missing.

### To go back to an earlier release

The earlier release ignores the table. It can stay, and the log goes on after the next upgrade.
