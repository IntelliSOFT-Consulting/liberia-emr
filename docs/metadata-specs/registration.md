# Metadata specification: registration

Covers only the two questions about SMS reminders (LE-16). The rest of the form is in
`config-national.json`, under `@openmrs/esm-patient-registration-app`.

> Status: ⚠ **interim**, until the Ministry of Health confirms the rules in
> [appointments.md](appointments.md), section 5. No message is sent yet.

DAK source: EMR.A.NDE7 *SMS consent*: "Yes / No, and whose phone it is", proposed. Traced in
[`../dak/traceability-registration.csv`](../dak/traceability-registration.csv).

## 1. Questions

In *Contact Details*, after *Telephone Number*.

| Question | Person attribute type | Answers |
| --- | --- | --- |
| May we send you appointment reminders by SMS? | *Appointment Reminders by SMS*, `personattributetypes.appointment-sms-agreed` | Yes (CIEL 1065), No (CIEL 1066), Not asked (local) |
| Is this phone shared? | *Shared Phone*, `personattributetypes.phone-shared` | The same |

- Both are optional and are shown always, also with no telephone number: a number can be added later.
- The form shows *Select an option* until an answer is chosen. That counts as *Not asked*.
- **To withdraw a Yes, choose No or Not asked.** Going back to *Select an option* also removes the answer, but
  the app does that in a separate request and shows no error if it fails.
- *Not asked* is a local concept, for the terminology owner. CIEL could not be searched for a term. CIEL
  1067 *Unknown* was not used, because it says something else.

## 2. Later changes

- **Where.** *Edit patient details* on the chart. The patient banner does not show the answers, because it can
  show text attributes only.
- **Who.** Whoever may register or edit patients, as for the telephone number. There is no new privilege.
- **Existing registrations** have no answer. They open, and save, without one.

## 3. History

Each answer is a row of its own, with who gave it and when. A changed or removed answer stays in the
database, voided, with who replaced it and when.

REST alone would not do this: an edit writes the new value over the old one, and only the last user and time
are left. `ReminderAnswerHistory` in `modules/liberiaemr` keeps the old row, for these two questions only.

- Saving the same answer again adds nothing, so asking again and hearing the same is not recorded.
- No page shows the history. The audit log has the changes too.
- **Merging two records.** Core lets the answer of the record that is merged away replace the other.
  `ReminderAnswerMerge` corrects this in the same transaction, for a merge made in any way through the service:

  | The records say | About reminders | About a shared phone |
  | --- | --- | --- |
  | The same | Unchanged | Unchanged |
  | One of them No | **No** | Not asked, unless one says Yes |
  | One of them Yes, none No | **Not asked** | **Yes** |

  A Yes that only one record has does not count for the merged one: it was given for the number in that
  record, and core may put the other number in its place. Ask again. Every earlier answer stays in the
  history.

## 4. Between facilities

- **Sync to central** sends the answers and their history. dbsync turns a coded answer into its concept UUID and
  back. Central needs the new attribute types first: until then the rows wait in its retry queue. Update
  central before the facilities.
- **Import from central** copies the name, address and identifiers of a client, not the telephone number or
  these answers (ADR 0013). At the new facility the client is *Not asked*, and is asked there.
- **At central** records of one person are linked, not merged (ADR 0005), so nothing is combined there. A merge
  at a facility arrives as the finished rows. Two facilities can still write different answers to one shared
  record. `ReminderDecisions` then needs every answer to be Yes.
- **Offline.** The distribution is built without offline support, so there is no offline registration. The app
  keeps the answers with the rest of the form if that changes; this was read in its code, not tried.
