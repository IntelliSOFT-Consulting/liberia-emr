# 0018: A log of who opened a client's record

**Status:** Proposed (1 January 2027). Three points are for the Ministry of Health: see [Open points](#open-points).
**Ticket:** LE-717

## Context

The audit log holds what was created, changed and deleted. The MOH ICT Unit also has to answer: who opened this client's
record, when, and in which role and place? The answer has to cover what the server gives out, whichever page or program
asked, and must not slow down the care that is given.

## Options

| | The auditlog module | The chart page says "opened" | The access log of the web server | A filter of our own |
| --- | --- | --- | --- | --- |
| Covers | Changes only. It listens to the saving of records, and its actions are created, updated and deleted | What is opened on that page | Each request | REST, FHIR and the older pages |
| User, role, place | Yes, for changes | Yes | Addresses only | Yes |
| Knows the record | Yes | The client | Only where the address names it | The client, and each record in the answer |
| Lines | One for each change | One for each chart | Some 60 for each chart | One for each sitting |
| Upkeep | A fork with a new action, its tables and its pages | A new version of an app | A reader and a retention of its own | One filter and one table of the `liberiaemr` module |

## Decision

1. **A filter of our own and a table of our own**, `liberiaemr_view_log`. `ViewLogFilter` stands outside the filters that
   decide an answer, so it sees what was sent. It notes the user, the roles, the location and the uuids in the address,
   and passes the answer on unchanged.
2. **One line for each user, client and sitting.** A sitting ends after 15 minutes without an opening (a setting). Another
   role or location, or a change of the server's clock, starts a new line. The line counts its answers and adds up the ways:
   application page, REST, FHIR, export, older page. The application's pages are known by a header that the OpenMRS
   frontend sends; it is a hint and not a proof.
3. **The client comes from the address**: a client, visit, encounter, observation, order, diagnosis, condition, allergy or
   programme that it names. Where the address names one record of another kind, the client is taken from the answer. An
   answer to a search, or a working list, is not an opened record.
4. **HIV, SRH and Private Consultation records get a line each.** They are found by the view privilege of their encounter
   type, in the answer itself, and only when the user holds that privilege. A record type that gets a view privilege later
   is covered without a change. The results page (`obstree`) gives concepts and values without the records they are from, so
   the client's records with an answer to one of those concepts are looked up, and only these get a line.
5. **Such a line is shown only to a reader with the same privilege.** The page and the answer give no total and no hint. One
   sentence, the same for every client, says that some kinds of records are left out. Such a record adds nothing to the
   line of the client: that line comes from the address only, as in point 3.
6. **Written on a thread of its own.** The request leaves a note and goes on. One writer makes the lines, so two requests at
   once make one line. What cannot be written waits and is tried again. What is lost is counted and told to the
   administrators.
7. **Nothing can be changed.** No address, page or role changes or removes a line. A clean-up by age is off until the
   Ministry sets a period of 90 days or more, and each run is in the audit log. So is each look at this log.
8. **Nothing of the record is kept**: no names, values, search words or addresses. A search by identifier is sent in the
   body and is logged with the uuid that it found.
9. **The lines stay on the server where the record was opened**, as the audit log does. Central would otherwise collect, for
   the whole country, which worker met which client. `validate-content.sh` fails if the table is added to
   `eip.watchedTables`.

## Cost, as measured

| | |
| --- | --- |
| Added to a request (test server) | 0.02 ms for an answer of 20 kB, 0.1 ms for 200 kB, 0.4 ms for 1 MB |
| A chart with 60 requests | 1 line, and 1 more for each HIV, SRH or Private Consultation record that the user may view and was shown; written in about 5 ms, away from the requests |
| One line on the disk, with indexes | About 300 bytes (1.5 million lines on MariaDB 10.11) |
| 2,000 opened records a day | About 220 MB a year |
| A page of results among 1.5 million lines | 1 to 3 ms; 0.3 seconds for a short time long ago |

## Consequences

- A page that lists clients can ask for a detail of each, and then each has a line with one or two answers. The number of
  answers tells it from an opened chart.
- An open chart that refreshes itself keeps a sitting going, so the last time of a line can be later than the last look.
- The database user of the reports can read this table, as it can read the whole `openmrs` database. No report uses it.
- An answer of more than 20 MB is not read for records. It is counted as missing, and the administrators are told.
- After a restart of the server, a sitting goes on in a new line.
- Each filter added to `config.xml` is part of the health check, and so is this one.

## Open points

1. **How long are the lines kept?** Nothing is removed until the Ministry decides. The ICT SOP asks for at least three months.
2. **Who reads them?** The ICT Auditor role, as for the audit log. Shall the person in charge of a facility, or a data
   protection officer, read them too? Who reads the lines of HIV, SRH and Private Consultation records? Today only a reader who
   also holds the clinical privilege, which the ICT Auditor does not.
3. **Does central get a copy or a summary?** Not now.
