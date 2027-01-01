# Metadata specification: Birth and death notifications

Printed birth and death notifications (LE-709), DAK process EMR.VR. They are printed for the family and the Ministry.
Nothing is sent to another system.

> Status: **first cut, not approved.** The official forms of the Ministry have not been received. The product owner
> decided on 1 January 2027 to use WHO and UN resources until then. Items marked ⚠ need the clinical team, the Ministry
> or the terminology owner.

Traced in [`../dak/traceability-vital-records.csv`](../dak/traceability-vital-records.csv).

## 1. Sources

| Source | Used for |
| --- | --- |
| WHO. *ICD-11 Reference Guide*. 2022. [PDF](https://icdcdn.who.int/icd11referenceguide/en/refguide.pdf), sections 2.15.2, 2.16, 2.25.4, 3.14.1 | The parts of the medical certificate of cause of death, who certifies, no list of causes, definitions of live birth, fetal death and stillbirth |
| WHO. *Death Certificate Exchange Format*. No date on the page. [Page](https://icd.who.int/docs/doris/en/json-format) | The items of the certificate and their answers |
| WHO and UNICEF. *Health sector contributions towards improving the civil registration of births and deaths in low-income countries*. 2021. [Record](https://iris.who.int/handle/10665/341911), [PDF](https://data.unicef.org/wp-content/uploads/2021/06/Health-sector-contributions-towards-improving-CR-of-births-and-deaths-UNICEF-WHO-guidance.pdf), section 3.3.1, chapter 4 with figure 4.1, annexes 1, 2 and 4 | Items of a birth and of a death notification, the order of the certificate |
| United Nations. *Principles and Recommendations for a Vital Statistics System, Revision 3*. 2014. [PDF](https://unstats.un.org/unsd/publication/SeriesM/seriesm_19_Rev3e.pdf), paragraphs 2, 66, 77, 85, 120, 124, 191, 193 | Topics for a birth, kinds of attendant at birth, definitions |
| University of Melbourne. *Handbook for doctors on cause-of-death certification*. [PDF](https://crvs.unescap.org/sites/default/files/resources/Handbook%20for%20doctors%20on%20cause%20of%20death%20certification.pdf), annex 1 | A second reading of the WHO 2016 form |

Read on 1 January 2027 as extracted text. ⚠ Three limits of that reading:

- In the ICD-11 guide the certificate is a **picture**, which was not seen. Its items come from the exchange format, figure
  4.1 and the handbook, which agree, but for one answer: the exchange format also has *One year or more before death* for
  the time of a pregnancy. Figure 4.1 does not. Our form does not either: it asks about the year before death, so an earlier
  pregnancy is answered with *No*.
- The UN table marks its core topics in **bold**, which the text does not keep. Which topics are core was not checked.
- Somebody should compare our form with the picture in section 3.14.1 before it is used.

We took the items and their order. The wording, the layout and the questions are ours. There is no WHO logo.

## 2. Forms

Nothing is typed twice. What the chart has is read from the chart when the paper is made.

| Form | Chart | Encounter type | Module |
| --- | --- | --- | --- |
| *3. Third Stage of Labor and Delivery* **1.4** | Mother | Labor & Delivery | Labor and Delivery |
| *Birth Record* 1.0, for a birth that Labor and Delivery did not record | Mother | *Birth Record* (new) | PNC |
| *Death Notification* 1.0 | The person who died | *Death Notification* (new) | General Consultation |

**Third Stage 1.4** adds optional questions only. Version 1.3 is frozen and stays in the reports and the access model.

| Question | For | Concept |
| --- | --- | --- |
| Date of birth | Each baby | `mch.birth-date-of-baby` |
| Head circumference | Each baby | `mch.head-circumference-at-birth` |
| Congenital abnormality seen, with a description | Each baby | `mch.congenital-abnormality`, `…-details` |
| Name of the baby, if given | Each baby | `mch.name-given-to-baby` |
| Gestational age at birth (completed weeks) | The birth | `kmc.gestational-age-at-birth` |
| Attendant at birth | The birth | `mch.birth-attendant` |
| Father: name, national ID, contact | The birth | `mch.father-*` |
| Person who gives these details: name, relationship, contact | The birth | `mch.birth-informant-*` |

- Up to 1.3 the form asked the time of birth and not the day. A birth at 23:50 that is recorded at 00:20 has another day.
  When the day is blank, the paper prints the day of the record and says that it is the date of the record.
- **Birth Record** asks the same questions and the place of birth, the delivery method, and for each baby the birth outcome,
  sex, weight and length. It is not counted in the delivery and birth reports, which read the Third Stage form only.
- A birth can be recorded long after it happened, for a woman who is pregnant again. Appointment reminders and the clean-up
  of appointments therefore count a birth outcome from the **date of birth** of that baby ([appointments.md](appointments.md) §5.2).

**Death Notification** has the items of the WHO certificate:

| Part | Questions |
| --- | --- |
| Death | Date, time, place, ward or name of the place |
| Frame A, part 1 | Lines a to d, each with the time from onset to death |
| Frame A, part 2 | Other significant conditions that contributed to death |
| Frame B | Surgery within 4 weeks, autopsy, manner of death, external cause, pregnancy, death of an infant |
| Certified by | Name, position, date |
| Next of kin | Name, relationship, contact |

- **The four causes of the DAK** are on the certificate as follows. Immediate: line a. Intermediate: the lines between.
  Underlying: the lowest line that is used. Contributing: part 2.
- **The causes are in the words of the certifier.** The ICD-11 guide says that an electronic certificate must not guide the
  certifier with a list of causes. So the answers of *Mark patient deceased* ([opd.md](opd.md) §5.2) are not offered here.
  The cause chosen there is the coded one. It is printed from the chart, under its own heading, and not asked again.
- **No ICD code is printed or worked out.** ⚠ Coding from the certificate is work for a coder or a coding tool.
- Only the date and the place of death are required. The causes may be blank, because a nurse may fill in the rest when
  nobody who may certify is there. A line below an empty line is refused.
- A date of death before the date of birth is refused.
- The date of death is filled from the chart. The birth weight and the weeks of pregnancy of an infant are too, when the
  user may read them.
- The form does **not** mark the client as deceased. It asks for that first, and the paper says so when it was not done, or
  when the two dates differ. A saved form stops appointment reminders ([appointments.md](appointments.md) §5.2).
- The WHO form gives the weight of an infant in grams. We ask and print kilograms, as every other form does.

## 3. Stillbirth

**A stillbirth gets no birth notification.** The card does not list it and the server refuses it. Only *Live birth* counts.

WHO defines a live birth by a sign of life after birth, at any length of pregnancy, and a fetal death by the absence of one.
A stillbirth is a fetal death at 22 completed weeks or more. The staff choose the outcome; nothing is worked out.

⚠ A stillbirth **can** use the WHO certificate: since 2016 there is one certificate for every death, stillbirths included,
with an item *Stillborn*. That item is **left out** here until the Ministry decides which form a stillbirth gets.

## 4. Number and history

`BN-DVVA8-PPDJ0-R5FF5-C` for a birth, `DN-…` for a death. The last character is a check.

- **The server works it out from the UUID of the record**: the baby on the delivery form, or the Death Notification. No
  counter is kept and no connection is needed. So two facilities, or two users at the same moment, give different records
  different numbers, and the same record the same number.
- **A restored backup cannot give a number twice.** A counter would start again at an old value.
- It has 75 bits of a digest. In ten million notifications, the chance that any two are the same is about one in a thousand
  million. Within a facility the server also compares, and refuses.
- A correction saves an answer anew with another UUID. The number comes from the first version, so it stays. ⚠ Removing a
  baby from the form and adding it again makes a new record, with a new number.
- The number is shown after the first print.

**Each print is an observation group in the encounter that holds the record**: number, record, and the reason of a reprint.
Who and when are its creator and creation date. The server writes it.

| Place | Why |
| --- | --- |
| **In the encounter** | **Chosen.** It goes to central with the encounter, is in every backup, and is read by the same users. No new table or privilege |
| A table of our own | No. The sync has a fixed list of tables and does not send it |
| The audit log | No. It is not synced, and its rows may be removed after some time |

- The print is recorded first and the paper made then. If it cannot be recorded, nothing is printed. The browser cannot tell
  whether the user cancelled, so a cancelled print counts.
- A reprint needs a reason. The paper says *Reprint*, how many, and why.
- **Nothing else writes the history**, not even an administrator over REST or FHIR (`PrintHistoryWrites`). It is moved,
  voided and restored with its encounter or patient, and a voided print still counts.
- **A printed record that is corrected to another outcome, or deleted, stays on the card** as *Printed before, no longer
  valid*, with its number and prints and without a print button. The paper is with the family, so staff must be able to see
  that the number was used.
- After a restore, prints made after the backup are missing at the facility. Central has those that were synced.
- Central prints nothing: a print recorded there would not reach the facility.

## 5. Paper

On the **Visits** page, card *Birth and death notifications*. The rules for hidden, missing and unread values are those of
the referral letter ([referral.md](referral.md) §5), with these additions:

- A birth or death that is itself a hidden value is not named, and cannot be printed.
- While sensitive values are hidden on a server, the cause in the chart is printed as hidden.
- *Not asked on this version of the form* is for a question that an earlier version did not have.
- If the form cannot be read, nothing is printed.
- The record is read before the print is recorded, to see that the paper can be made, and **again after it**. The paper is
  made from the second reading. If that fails, nothing is printed, and the message says that the print was recorded.
- Two Death Notifications of one client: the card and the paper warn. Each has its own number, and only one can be right.
- Two records with births within 42 days of each other, which is one delivery in the reports: the card warns. Twins on one
  record give no warning.
- The delivery method is left out when the labor forms of the visit have more than one.

**The layout is configuration**: `vitalNotifications.birth` in `config-mch.json` and `.death` in `config-opd.json`. The
Ministry can change the title, the lines above it, the sections, which lines they have, their order and labels, lines to
write on, and the signatures. A line names a question of the form or a field of the chart; the chart extension's README
lists the fields. A test checks that every name exists.

- It is text only. HTML and scripts are printed as text.
- A new question needs a new form version, and a logo needs code.
- The change reaches a facility with the next release, as every configuration file does.
- The number, the reprint notice, and the notices about hidden and wrong values are always printed.
- **`isOfficial` is false.** Until it is true, the sheet and the margin of every page say *Stand-in layout. This is not the
  official form of the Ministry of Health.*

## 6. Access

No role or privilege changed. Whoever may open the record may print it, also with read access only.

| Record | Who prints |
| --- | --- |
| Birth on the Third Stage form | Midwife, Nurse, Physician Assistant, Clinician, Facility in-charge, Systems Administrator |
| Birth Record | The same without the Physician Assistant, who does not read PNC |
| Death Notification | Nurse, Physician Assistant, Clinician, Facility in-charge, Systems Administrator |

⚠ A **Midwife** cannot record or print a death, because General Consultation is closed to that role. A **Records Officer**, whom
the DAK names for this process, does not read observations and prints nothing.

## 7. Concepts

⚠ **Terminology owner.** Reused: CIEL 159917 and its answers, 5916, 1537, 1065, 1066, 1067, all in use already. The rest are
local and unmapped, in the three files `vital_records-*.csv`. CIEL could not be searched for the items of the certificate,
head circumference at birth, congenital abnormality or the attendant at birth.

## 8. ⚠ Questions, and what we use until they are answered

For the Ministry:

| # | Question | Used now |
| --- | --- | --- |
| 1 | What are the official birth and death forms? | The items of WHO and UNICEF 2021, annexes 2 and 4, in our own layout |
| 2 | Which form does a stillbirth get, and from which week or weight? | None. WHO: the same certificate as a death; 22 completed weeks. For registration: 500 g, else 22 weeks, else 25 cm |
| 3 | Who may certify a cause of death? Is a Physician Assistant or a nurse allowed? | Anybody who may open the form. WHO: a doctor or another qualified certifier. The name and position are printed |
| 4 | Who codes the causes, in ICD-10 or ICD-11? | Nobody. The words are printed |
| 5 | Must a Midwife record and print a death, and a Records Officer print? That needs *Manage General Consultation*, or a privilege of its own | No |
| 6 | Does the Ministry give out its own numbers? | The number of §4. WHO and UNICEF name no rule |
| 7 | Who gets a copy, and are two copies two prints? | Each print is recorded |
| 8 | Are the details of the father and the informant allowed in the chart of the mother? WHO and UNICEF have both | Optional |
| 9 | May the cause of death be on the paper that the family gets? | It is on it. The WHO certificate has one sheet |
| 10 | Nationality and marital status are in annex 4 and not in the chart. Must registration ask them? | Lines to write on |

For the clinical team:

11. Are the questions of Third Stage 1.4 acceptable in the labor ward, and should the date of birth be required?
12. The minimum notification of WHO and UNICEF (tables A2.1 to A2.3) does not have the HIV status of the mother. Only the wider
    list for maternal and child health programmes (table A2.4) has it. It is **not** printed. Does the clinical team agree?
13. Is *Yes* or *No* with a description enough for a congenital abnormality, or is a coded list needed?
14. Which *manner of death* answers may be used without the police?
15. A newborn whose mother has no chart cannot get a Birth Record. How often does that happen?

## 9. Not covered

The reviews of maternal and perinatal deaths, links between the records of mother and baby, a notification from the chart of
the baby, and ICD codes. That one birth is on both forms is a warning on the card, and nothing prevents it.
