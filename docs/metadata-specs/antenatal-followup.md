# Metadata specification: following up missed antenatal contacts

DAK process E, ANC Follow-up (LE-671): a list of women whose next antenatal contact is overdue, and one short
form, *Antenatal Follow-up Attempt* v1.0, in `content-packages/content-liberia-mch/`.

> Status: **first cut, not clinically approved.** Items marked ⚠ need the clinical team, the MOH or the
> terminology owner.

DAK source: the DAK document, traced in
[`../dak/traceability-anc-followup.csv`](../dak/traceability-anc-followup.csv). The data dictionary has no data
elements for this process. Only *Return date* (`LBR.EMR.DE.30`, on the ANC tab) belongs to it.

## 1. The process

| DAK step | In the system |
| --- | --- |
| 1. Review overdue visits list: "mothers whose scheduled ANC contact has passed its due date and grace window with no visit recorded" | Home page, **Overdue antenatal contacts** (section 2). No grace window: ⚠ question 1 |
| 2. Visit overdue? "Health worker confirms whether the mother's contact is genuinely overdue" | The name opens her chart. If the contact is not overdue, nothing is recorded and she stays on the list |
| 3. Call mother (phone reminder), "before escalating" | The list shows her phone number. The form says *Phone first*, and does not enforce the order |
| 4. Reached by phone? | *Was she reached?* |
| 5. Will she return? "If she declines or is unsure, the case is escalated to the CHW" | *Will she return for antenatal care?* Yes, No, Not sure |
| 6. Notify CHW of missed visit: "currently a manual step, not system-driven" | Result *Handed over to the CHW*, with the name of the CHW. Nobody is notified |
| 7. Trace mother (home visit), "up to the agreed number of attempts" | One form for each attempt. The list shows how many. The number is not given: ⚠ question 2 |
| 8. Mother reached? Re-engaged, "Confirmed at another facility", or "Not reached after attempts" | Results *Re-booked*, *Transferred out*, *Lost to follow-up* |
| 9. Notify nurse of outcome | The nurse records what the CHW reports, with the method *Home visit*. CHWs do not use the system |
| 10. Re-book ANC contact, "Her episode remains Active" | *New date agreed*. It books the appointment (section 4) |
| 11. Close ANC episode "with the corresponding coded reason and date" | The result and the date of the attempt. The programme enrolment is completed by hand (section 3) |

*Delivered*, *Pregnancy loss* and *Maternal death* are closure reasons of process D, item 13. The form offers
them because staff often learn this from the call, and no other form may hold it. *Referral*, the sixth reason, is
left out: a woman who was referred is still pregnant and may still need a call. ⚠ Question 5.

## 2. The list

**On the list:** a woman whose latest antenatal contact was at this facility, whose pregnancy is still open, and
whose due date is before today. One row for each woman. *Days overdue* is 1 on the day after the due date.

### What *due* means

The **return date** that the provider wrote at her latest antenatal contact: CIEL 5096 on *ANC Initial Visit* and
*ANC Follow-up Visit*, or the scheduled date on the withdrawn *1. ANC Form*. When she was re-booked at a later
follow-up attempt, the latest **new date agreed** replaces it.

| Source | Decision |
| --- | --- |
| Return date on the antenatal form | **Chosen.** Required on both forms, chosen by the provider for this woman, and the date she was told |
| Contact schedule, 12 to 40 weeks ([antenatal-schedule.md](antenatal-schedule.md)) | No. It is worked out and never saved. It gives "about" a date when the weeks and the LMP disagree, and the window of a contact is "to be agreed". A provider may also ask a woman to come sooner |
| Booked appointment ([appointments.md](appointments.md)) | No. The return date already books it, so it normally says the same. Bookings from before 2027 are for the Outpatient Department, so they do not say that they are antenatal. *Missed* is set by hand |

- **Nothing is estimated.** A pregnant woman whose latest contact has no return date is not listed. The page says
  how many there are. Earlier form versions did not require the date.
- **No threshold and no setting.** The list starts at day 1 and sorts by days overdue, longest first by default.
- **An appointment moved by hand** does not change the due date. Record an attempt with the new date.

### Leaving the list

| Event | Rule |
| --- | --- |
| A later antenatal contact | At any facility this server knows. If it was at another one, she leaves this list |
| Labour, delivery or postnatal record | Any on her own chart, from the day of the contact. Records on a baby's chart do not count |
| Programme completed | An Antenatal Care enrolment completed on or after the contact, if no other is still open |
| Follow-up closed | The **latest** attempt says transferred out, lost, delivered, pregnancy loss or died |
| Re-booked | Until the new date passes |
| She died, or her record is voided | A merged record is listed under the one that is kept |

- She **returns** when the record that took her off is voided or corrected.
- A woman who comes back after being closed starts again: only attempts after the day of her latest contact count.
- A second pregnancy is a new contact after the last delivery. Twins are one pregnancy and one row.
- A woman with two open enrolments has one row, and stays until both are completed.

⚠ Limits:

- **A woman sent home after false labour leaves the list**, because she has a labour record. She returns with her
  next antenatal contact.
- A pregnancy that ended with no record here stays on the list, however long ago, until somebody records a result.
- The DAK also sends a woman who passed her expected delivery date to this process. The date is not recorded, so
  she is listed only when her return date passes.

### Columns

| Column | From |
| --- | --- |
| Client and identifier | Preferred name and preferred identifier. The name opens the chart at Visits |
| Phone | *Telephone Number* of the registration, for a user who holds `Get People` |
| Date due, days overdue | As above, to today on the server |
| Last contact | Date of the latest antenatal contact |
| Last follow-up attempt | Result, number of attempts since the last contact, date, method and whether she was reached |

**No clinical answer is shown or sent**: no gestational age, danger sign, test or note. The results that would tell
something about the pregnancy close the follow-up, so they never appear. The hiding of sensitive values
([ADR 0016](../adr/0016-sensitive-values.md)) does not reach this list, as it does not reach the open referrals.

**Where.** As the open referrals list ([referral.md](referral.md), section 3): each facility lists the contacts
recorded at its own locations, and any saved with no location. Central has no such list.

**Speed.** On MariaDB 10.11 with 900,000 encounters, 3.75 million observations and 99,000 antenatal contacts, one
page took 0.6 to 1.2 seconds. It is read from the live records each time. Nothing is stored.

## 3. The form

Encounter type *Antenatal Follow-up Attempt*. Variables are under `concept.mch.followup-*` unless named.

| Question | Saved as | Required |
| --- | --- | --- |
| Date of the attempt | encounter date | Yes, not in the future |
| How was she contacted? Phone call, home visit, message | `method` | Yes |
| Was she reached? | `reached`; CIEL 1065, 1066 | Yes |
| Will she return for antenatal care? Yes, No, Not sure | `will-return`; CIEL 1065, 1066, 1067 | No. Asked when she was reached |
| Result of this attempt | `result` | Yes |
| New date agreed | CIEL 5096 | When re-booked |
| Name of the CHW | `chw`, text | No. Asked when handed over, or for a home visit |
| Note | `note`, text | No |

| Result | Saved as | Closes |
| --- | --- | --- |
| Re-booked | `result-rebooked` | No |
| Handed over to the CHW for a home visit | `result-handed-over` | No |
| No result yet: another attempt is needed | `result-try-again` | No |
| Transferred out | `mch.anc-transferred-out`, the state concept of the ANC programme | Yes |
| Lost to follow-up | `national.lost-to-follow-up`, as in HIV and NCD care | Yes |
| She has delivered; Pregnancy loss | `result-delivered`; `result-pregnancy-loss` | Yes |
| She has died | CIEL 159 | Yes |

The form refuses what the DAK steps rule out: re-booked when she was not reached or did not say yes, lost to
follow-up when she was reached, and a new date before the attempt. It sets no order and no number of attempts.

**What closing does not do.** It does not complete the *Antenatal Care* programme, mark the client as deceased or
record a delivery. The form says so. A Physician Assistant and a Facility in-charge can see programmes but not
change them, so a nurse or midwife completes the enrolment.

### No visit is needed

**Record attempt** on the list opens the form without a visit. A phone call is not an attendance, and starting a
visit for it would count one.

- In the chart, **Clinical forms** asks for an active visit before it opens. This form is therefore not on that
  menu.
- The patient forms app has a second entry point, made for pages outside the chart, that takes the visit as an
  optional value. The Wards page uses it. The list uses the same one and passes no visit.
- The server saves an encounter without a visit. If she has a visit open at that time, OpenMRS puts the attempt in it.
- To correct an attempt: chart, **Visits**, **All encounters**, **Edit this encounter**. That needs no visit either.
- The referral feedback solved this in another way, by editing the first form ([referral.md](referral.md), section
  2). Here each attempt must keep its own date and result, so each is a new form.

⚠ To check on a running server: that an attempt saved from the list has no visit and shows under *All encounters*.

## 4. Booking the new date

*New date agreed* is the same concept as the return date on the antenatal forms, so **saving it books the
appointment** through the listener that is already there ([appointments.md](appointments.md), section 4). There is
no new booking tool and no link to choose a slot. The known limits of that listener apply:

- the booking is for Antenatal Care at 08:00;
- the missed appointment stays *Scheduled* until someone changes it;
- a second booking made by hand is a duplicate. The form warns about it.

## 5. Concepts

⚠ **Terminology owner.** CIEL 5096 (SOAP) and 1067 were read from the exports that `content-common` ships. CIEL
1065, 1066 and 159 are already in use. The exports have no term for a phone call, a home visit, a follow-up
attempt or its results, so those in `concepts-missed-anc-mch.csv` are local and unmapped.

## 6. Access

The form and its encounter type belong to **ANC**, the module of the antenatal forms. The encounter type also
names `Manage ANC` as its view and edit privilege. No role or privilege changed.

| Role | List and form |
| --- | --- |
| Nurse, Midwife, Physician Assistant, Facility in-charge, Systems Administrator | See the list, record and read attempts |
| Clinician | None. Does not hold `Manage ANC` |
| Registrar, Lab Technician, Pharmacist, Finance, Records Officer | None |

The list is shown only to a user who could open both the antenatal contact and the attempt in the chart. The rule
is asked of the same code ([module-access-enforcement.md](../security/module-access-enforcement.md), *A list read
with SQL*).

## 7. ⚠ Questions

For the clinical team:

1. How many days after the return date is a contact missed? The DAK names a grace window and gives no length. The
   list starts at day 1.
2. What is the agreed number of attempts before *Lost to follow-up*? Is it counted in calls, in home visits, or both?
3. Is the return date the right *due* date, or should the contact schedule decide when they differ?
4. Should a labour record that did not end in a delivery take a woman off the list, as it does now?
5. Are *She has delivered*, *Pregnancy loss* and *She has died* wanted as results here? Should *Referral* close the
   follow-up too?
6. Should a woman be listed when her expected delivery date passes with no delivery, before her return date?
7. After how long should a woman leave the list by herself, if ever?
8. Should closing the follow-up also complete the Antenatal Care programme?
9. Is a list of reasons for not coming wanted? The DAK asks to "identify barriers to attendance". It is free text
   now, so it cannot be counted.
10. Must every attempt name the CHW?

For the MOH:

11. Should Registrars make these calls? Should the Clinician role see the list? Neither can today.
12. What may a message to a woman say? The system sends none.

## 8. Not covered

Messages sent by the system, access for CHWs, postnatal or other missed visits, and the lost to follow-up
indicator.
